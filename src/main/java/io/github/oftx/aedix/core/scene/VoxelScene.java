package io.github.oftx.aedix.core.scene;

import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixException.ErrorCode;
import io.github.oftx.aedix.core.geometry.LayerTransformer;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.core.selection.SelectionState;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Thread-safe, transactional layered voxel scene with optimistic revision guards,
 * write-lock enforcement, preview/commit staging, undo/redo history, and opId idempotency.
 */
public final class VoxelScene {

    private static final int MAX_UNDO_DEPTH = 32;
    private static final int MAX_RECEIPTS = 128;
    private static final int MAX_OPS_PER_CALL = 256;
    private static final int MAX_LAYER_VOXELS = 250_000;
    private static final Pattern BLOCK_STATE_PATTERN = Pattern.compile(
            "^[a-z0-9_.-]+:[a-z0-9_./-]+(\\[[a-z0-9_]+=[a-z0-9_]+(,[a-z0-9_]+=[a-z0-9_]+)*])?$"
    );

    private final Map<String, Map<BlockCoord, String>> layers = new LinkedHashMap<>();
    private final Deque<Map<String, Map<BlockCoord, String>>> undoStack = new ArrayDeque<>();
    private final Deque<Map<String, Map<BlockCoord, String>>> redoStack = new ArrayDeque<>();
    private final Map<String, PreviewCandidate> pendingPreviews = new LinkedHashMap<>();
    private final LinkedHashMap<String, OpReceipt> opReceipts = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, OpReceipt> eldest) {
            return size() > MAX_RECEIPTS;
        }
    };

    public record DisplayVoxel(String blockState, boolean stagedPreview) {}

    private long revision = 0;
    private long mutationVersion = 0;
    private long previewSeq = 0;

    public synchronized long revision() {
        return revision;
    }

    /**
     * Monotonic version incremented on every committed OR staged preview mutation.
     */
    public synchronized long mutationVersion() {
        return mutationVersion;
    }

    public synchronized Optional<OpReceipt> findReceipt(String opId) {
        if (opId == null || opId.isBlank()) {
            return Optional.empty();
        }
        String clean = opId.trim();
        OpReceipt exact = opReceipts.get(clean);
        if (exact != null) {
            return Optional.of(exact);
        }
        OpReceipt latest = null;
        for (OpReceipt r : opReceipts.values()) {
            if (clean.equals(r.opId())) {
                latest = r;
            }
        }
        return Optional.ofNullable(latest);
    }

    public synchronized Map<String, Object> previewOps(
            String opId,
            Long expectedRevision,
            String layerId,
            boolean replaceLayer,
            List<VoxelOp> ops,
            SelectionState selection
    ) {
        BlockCoord origin = (selection != null && selection.region().isPresent())
                ? selection.region().get().min()
                : new BlockCoord(0, 0, 0);
        return previewOps(opId, expectedRevision, layerId, replaceLayer, ops, selection, origin);
    }

    public synchronized Map<String, Object> previewOps(
            String opId,
            Long expectedRevision,
            String layerId,
            boolean replaceLayer,
            List<VoxelOp> ops,
            SelectionState selection,
            BlockCoord origin
    ) {
        return previewOps(opId, expectedRevision, layerId, replaceLayer, ops, selection, origin, null);
    }

    public synchronized Map<String, Object> previewOps(
            String opId,
            Long expectedRevision,
            String layerId,
            boolean replaceLayer,
            List<VoxelOp> ops,
            SelectionState selection,
            BlockCoord origin,
            java.util.function.Function<Map<BlockCoord, String>, Map<BlockCoord, String>> postProcessor
    ) {
        String cleanOpId = requireOpId(opId);
        OpReceipt existing = findExistingReceipt("preview_voxel_ops", cleanOpId);
        if (existing != null) {
            return existing.result();
        }

        RegionBox region = (selection != null) ? selection.region().orElse(null) : null;
        BlockCoord safeOrigin = region != null ? region.min() : (origin != null ? origin : new BlockCoord(0, 0, 0));
        checkRevision(expectedRevision);

        String cleanLayer = requireLayerId(layerId);
        if (ops == null || ops.isEmpty()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "ops must contain at least one operation");
        }
        if (ops.size() > MAX_OPS_PER_CALL) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "Too many ops in one call (max " + MAX_OPS_PER_CALL + ")");
        }

        Map<BlockCoord, String> currentLayer = layers.getOrDefault(cleanLayer, Map.of());
        Map<BlockCoord, String> proposed = replaceLayer ? new HashMap<>() : new HashMap<>(currentLayer);

        if (replaceLayer && selection != null && selection.writeLock().isPresent()) {
            // Preserve blocks outside the write-lock when replacing a layer under a local write-lock
            for (Map.Entry<BlockCoord, String> entry : currentLayer.entrySet()) {
                BlockCoord world = toWorld(safeOrigin, entry.getKey());
                if (!selection.isWritable(world)) {
                    proposed.put(entry.getKey(), entry.getValue());
                }
            }
        }

        List<String> warnings = new ArrayList<>();
        for (VoxelOp op : ops) {
            applyOp(op, proposed, region, safeOrigin, selection);
        }
        if (postProcessor != null) {
            Map<BlockCoord, String> processed = postProcessor.apply(Collections.unmodifiableMap(proposed));
            if (processed != null) {
                proposed = new HashMap<>(processed);
            }
        }
        if (proposed.size() > MAX_LAYER_VOXELS) {
            throw new AedixException(ErrorCode.OUT_OF_BOUNDS,
                    "Layer '" + cleanLayer + "' exceeds safety cap of " + MAX_LAYER_VOXELS + " voxels");
        }

        int changedCount = countLayerDelta(currentLayer, proposed);
        if (changedCount == 0) {
            warnings.add("Preview produced no net block changes in layer '" + cleanLayer + "'.");
        }

        String previewId = "prv-" + (++previewSeq);
        PreviewCandidate candidate = new PreviewCandidate(
                previewId,
                cleanOpId,
                revision,
                cleanLayer,
                replaceLayer,
                Collections.unmodifiableMap(proposed),
                changedCount,
                List.copyOf(warnings)
        );
        pendingPreviews.put(previewId, candidate);
        mutationVersion++;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("preview_id", previewId);
        result.put("op_id", cleanOpId);
        result.put("base_revision", revision);
        result.put("layer_id", cleanLayer);
        result.put("replace_layer", replaceLayer);
        result.put("blocks_changed", changedCount);
        result.put("layer_total_blocks", proposed.size());
        result.put("warnings", candidate.warnings());

        recordReceipt(cleanOpId, "preview_voxel_ops", result);
        return result;
    }

    /**
     * Stages a precomputed selection-local block map (e.g. from procedural scripts, layer transforms,
     * or auto-connect fixes) through the same transactional preview/commit, write-lock, and opId pipeline.
     */
    public synchronized Map<String, Object> previewBlockMap(
            String opId,
            Long expectedRevision,
            String layerId,
            boolean replaceLayer,
            Map<BlockCoord, String> blockMap,
            SelectionState selection,
            String actionName,
            List<String> extraWarnings
    ) {
        BlockCoord origin = (selection != null && selection.region().isPresent())
                ? selection.region().get().min()
                : new BlockCoord(0, 0, 0);
        return previewBlockMap(opId, expectedRevision, layerId, replaceLayer, blockMap, selection, origin, actionName, extraWarnings);
    }

    public synchronized Map<String, Object> previewBlockMap(
            String opId,
            Long expectedRevision,
            String layerId,
            boolean replaceLayer,
            Map<BlockCoord, String> blockMap,
            SelectionState selection,
            BlockCoord origin,
            String actionName,
            List<String> extraWarnings
    ) {
        String cleanOpId = requireOpId(opId);
        String resolvedAction = (actionName == null || actionName.isBlank()) ? "preview_block_map" : actionName.trim();
        OpReceipt existing = findExistingReceipt(resolvedAction, cleanOpId);
        if (existing != null) {
            return existing.result();
        }

        RegionBox region = (selection != null) ? selection.region().orElse(null) : null;
        BlockCoord safeOrigin = region != null ? region.min() : (origin != null ? origin : new BlockCoord(0, 0, 0));
        checkRevision(expectedRevision);

        String cleanLayer = requireLayerId(layerId);
        Map<BlockCoord, String> currentLayer = layers.getOrDefault(cleanLayer, Map.of());
        Map<BlockCoord, String> proposed = replaceLayer ? new HashMap<>() : new HashMap<>(currentLayer);

        if (replaceLayer && selection != null && selection.writeLock().isPresent()) {
            for (Map.Entry<BlockCoord, String> entry : currentLayer.entrySet()) {
                BlockCoord world = toWorld(safeOrigin, entry.getKey());
                if (!selection.isWritable(world)) {
                    proposed.put(entry.getKey(), entry.getValue());
                }
            }
        }

        if (blockMap != null) {
            for (Map.Entry<BlockCoord, String> entry : blockMap.entrySet()) {
                BlockCoord local = entry.getKey();
                String state = entry.getValue();
                if (state == null || state.isBlank()) {
                    validateWritable(local, region, safeOrigin, selection);
                    proposed.remove(local);
                } else {
                    String cleanBlock = validateBlockState(state);
                    validateWritable(local, region, safeOrigin, selection);
                    proposed.put(local, cleanBlock);
                }
            }
        }

        if (proposed.size() > MAX_LAYER_VOXELS) {
            throw new AedixException(ErrorCode.OUT_OF_BOUNDS,
                    "Layer '" + cleanLayer + "' exceeds safety cap of " + MAX_LAYER_VOXELS + " voxels");
        }
        verifyDeltaWithinLock(currentLayer, proposed, region, safeOrigin, selection);

        List<String> warnings = new ArrayList<>();
        if (extraWarnings != null) {
            warnings.addAll(extraWarnings);
        }
        int changedCount = countLayerDelta(currentLayer, proposed);
        if (changedCount == 0) {
            warnings.add("Preview produced no net block changes in layer '" + cleanLayer + "'.");
        }

        String previewId = "prv-" + (++previewSeq);
        PreviewCandidate candidate = new PreviewCandidate(
                previewId,
                cleanOpId,
                revision,
                cleanLayer,
                replaceLayer,
                Collections.unmodifiableMap(proposed),
                changedCount,
                List.copyOf(warnings)
        );
        pendingPreviews.put(previewId, candidate);
        mutationVersion++;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("preview_id", previewId);
        result.put("op_id", cleanOpId);
        result.put("base_revision", revision);
        result.put("layer_id", cleanLayer);
        result.put("replace_layer", replaceLayer);
        result.put("blocks_changed", changedCount);
        result.put("layer_total_blocks", proposed.size());
        result.put("warnings", candidate.warnings());

        recordReceipt(cleanOpId, resolvedAction, result);
        return result;
    }

    public synchronized Map<BlockCoord, String> layerBlocks(String layerId) {
        if (layerId == null || layerId.isBlank()) {
            return Map.of();
        }
        Map<BlockCoord, String> layer = layers.get(layerId.trim());
        return layer == null ? Map.of() : Collections.unmodifiableMap(new HashMap<>(layer));
    }

    public synchronized boolean hasLayer(String layerId) {
        return layerId != null && !layerId.isBlank() && layers.containsKey(layerId.trim());
    }

    public synchronized Map<String, Object> commitPreview(
            String opId,
            String previewId,
            Long expectedRevision,
            SelectionState selection
    ) {
        BlockCoord origin = (selection != null && selection.region().isPresent())
                ? selection.region().get().min()
                : new BlockCoord(0, 0, 0);
        return commitPreview(opId, previewId, expectedRevision, selection, origin);
    }

    public synchronized Map<String, Object> commitPreview(
            String opId,
            String previewId,
            Long expectedRevision,
            SelectionState selection,
            BlockCoord origin
    ) {
        String cleanOpId = requireOpId(opId);
        OpReceipt existing = findExistingReceipt("commit_preview", cleanOpId);
        if (existing != null) {
            return existing.result();
        }

        RegionBox region = (selection != null) ? selection.region().orElse(null) : null;
        BlockCoord safeOrigin = region != null ? region.min() : (origin != null ? origin : new BlockCoord(0, 0, 0));
        checkRevision(expectedRevision);

        if (previewId == null || previewId.isBlank()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "preview_id is required");
        }
        PreviewCandidate candidate = pendingPreviews.get(previewId.trim());
        if (candidate == null) {
            throw new AedixException(ErrorCode.PREVIEW_NOT_FOUND, "Pending preview not found: " + previewId);
        }
        if (candidate.baseRevision() != revision) {
            throw new AedixException(ErrorCode.STALE_REVISION,
                    "Preview " + previewId + " was staged at revision " + candidate.baseRevision()
                            + ", but current revision is " + revision);
        }

        // Re-verify write-lock in case the user tightened the lock after staging
        Map<BlockCoord, String> currentLayer = layers.getOrDefault(candidate.layerId(), Map.of());
        verifyDeltaWithinLock(currentLayer, candidate.proposedLayerBlocks(), region, safeOrigin, selection);

        pushUndoSnapshot();
        if (candidate.proposedLayerBlocks().isEmpty()) {
            layers.remove(candidate.layerId());
        } else {
            layers.put(candidate.layerId(), new HashMap<>(candidate.proposedLayerBlocks()));
        }
        redoStack.clear();
        pendingPreviews.remove(candidate.previewId());
        revision++;
        mutationVersion++;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("committed", true);
        result.put("preview_id", candidate.previewId());
        result.put("op_id", cleanOpId);
        result.put("layer_id", candidate.layerId());
        result.put("blocks_changed", candidate.blocksChanged());
        result.put("scene_revision", revision);

        recordReceipt(cleanOpId, "commit_preview", result);
        return result;
    }

    public synchronized Map<String, Object> discardPreview(String opId, String previewId) {
        String cleanOpId = requireOpId(opId);
        OpReceipt existing = findExistingReceipt("discard_preview", cleanOpId);
        if (existing != null) {
            return existing.result();
        }
        if (previewId == null || previewId.isBlank()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "preview_id is required");
        }
        PreviewCandidate removed = pendingPreviews.remove(previewId.trim());
        if (removed == null) {
            throw new AedixException(ErrorCode.PREVIEW_NOT_FOUND, "Pending preview not found: " + previewId);
        }
        mutationVersion++;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("discarded", true);
        result.put("preview_id", removed.previewId());
        result.put("op_id", cleanOpId);
        result.put("scene_revision", revision);

        recordReceipt(cleanOpId, "discard_preview", result);
        return result;
    }

    public synchronized Map<String, Object> undo(String opId, Long expectedRevision) {
        String cleanOpId = requireOpId(opId);
        OpReceipt existing = findExistingReceipt("undo_scene", cleanOpId);
        if (existing != null) {
            return existing.result();
        }
        checkRevision(expectedRevision);

        if (undoStack.isEmpty()) {
            Map<String, Object> noop = Map.of(
                    "undone", false,
                    "scene_revision", revision,
                    "undo_depth", 0,
                    "redo_depth", redoStack.size()
            );
            recordReceipt(cleanOpId, "undo_scene", noop);
            return noop;
        }

        redoStack.push(deepCopyLayers(layers));
        restoreLayers(undoStack.pop());
        pendingPreviews.clear();
        revision++;
        mutationVersion++;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("undone", true);
        result.put("op_id", cleanOpId);
        result.put("scene_revision", revision);
        result.put("undo_depth", undoStack.size());
        result.put("redo_depth", redoStack.size());
        recordReceipt(cleanOpId, "undo_scene", result);
        return result;
    }

    public synchronized Map<String, Object> redo(String opId, Long expectedRevision) {
        String cleanOpId = requireOpId(opId);
        OpReceipt existing = findExistingReceipt("redo_scene", cleanOpId);
        if (existing != null) {
            return existing.result();
        }
        checkRevision(expectedRevision);

        if (redoStack.isEmpty()) {
            Map<String, Object> noop = Map.of(
                    "redone", false,
                    "scene_revision", revision,
                    "undo_depth", undoStack.size(),
                    "redo_depth", 0
            );
            recordReceipt(cleanOpId, "redo_scene", noop);
            return noop;
        }

        pushUndoSnapshot();
        restoreLayers(redoStack.pop());
        pendingPreviews.clear();
        revision++;
        mutationVersion++;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("redone", true);
        result.put("op_id", cleanOpId);
        result.put("scene_revision", revision);
        result.put("undo_depth", undoStack.size());
        result.put("redo_depth", redoStack.size());
        recordReceipt(cleanOpId, "redo_scene", result);
        return result;
    }

    public synchronized Map<String, Object> clear(String opId, Long expectedRevision) {
        String cleanOpId = requireOpId(opId);
        OpReceipt existing = findExistingReceipt("clear_scene", cleanOpId);
        if (existing != null) {
            return existing.result();
        }
        checkRevision(expectedRevision);

        boolean hadPending = !pendingPreviews.isEmpty();
        if (!layers.isEmpty()) {
            pushUndoSnapshot();
            layers.clear();
            redoStack.clear();
            revision++;
            mutationVersion++;
        } else if (hadPending) {
            mutationVersion++;
        }
        pendingPreviews.clear();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("cleared", true);
        result.put("op_id", cleanOpId);
        result.put("scene_revision", revision);
        recordReceipt(cleanOpId, "clear_scene", result);
        return result;
    }

    /**
     * Atomically rotates, mirrors, and/or translates every committed layer around a shared pivot,
     * updating directional block states and pushing a single undo snapshot.
     */
    public synchronized Map<String, Object> transformAllLayers(
            String opId,
            Long expectedRevision,
            int rotateYDegrees,
            String mirrorAxis,
            BlockCoord translation,
            BlockCoord explicitPivot,
            SelectionState selection,
            BlockCoord origin
    ) {
        String cleanOpId = requireOpId(opId);
        OpReceipt existing = findExistingReceipt("transform_scene", cleanOpId);
        if (existing != null) {
            return existing.result();
        }
        checkRevision(expectedRevision);

        Map<BlockCoord, String> merged = mergedBlocks();
        if (merged.isEmpty()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "VoxelScene has no committed blocks to transform");
        }

        BlockCoord pivot = explicitPivot != null ? explicitPivot : computeBoundsCenter(merged);
        BlockCoord shift = translation != null ? translation : new BlockCoord(0, 0, 0);
        RegionBox region = (selection != null) ? selection.region().orElse(null) : null;
        BlockCoord safeOrigin = region != null ? region.min() : (origin != null ? origin : new BlockCoord(0, 0, 0));

        Map<String, Map<BlockCoord, String>> nextLayers = new LinkedHashMap<>();
        int normalizedDeg = 0;
        String cleanMirror = "none";
        int totalBlocks = 0;

        for (Map.Entry<String, Map<BlockCoord, String>> entry : layers.entrySet()) {
            if (entry.getValue().isEmpty()) {
                continue;
            }
            LayerTransformer.TransformResult tr = LayerTransformer.transform(
                    entry.getValue(), rotateYDegrees, mirrorAxis, shift, pivot
            );
            normalizedDeg = tr.rotateYDegrees();
            cleanMirror = tr.mirrorAxis();
            verifyDeltaWithinLock(entry.getValue(), tr.blocks(), region, safeOrigin, selection);
            nextLayers.put(entry.getKey(), new HashMap<>(tr.blocks()));
            totalBlocks += tr.blocks().size();
        }

        pushUndoSnapshot();
        layers.clear();
        layers.putAll(nextLayers);
        redoStack.clear();
        pendingPreviews.clear();
        revision++;
        mutationVersion++;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("transformed", true);
        result.put("op_id", cleanOpId);
        result.put("scene_revision", revision);
        result.put("layers_transformed", List.copyOf(layers.keySet()));
        result.put("total_blocks", totalBlocks);
        result.put("rotate_y", normalizedDeg);
        result.put("mirror", cleanMirror);
        result.put("translate", List.of(shift.x(), shift.y(), shift.z()));
        result.put("pivot", List.of(pivot.x(), pivot.y(), pivot.z()));
        recordReceipt(cleanOpId, "transform_scene", result);
        return result;
    }

    private static BlockCoord computeBoundsCenter(Map<BlockCoord, String> blocks) {
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (BlockCoord c : blocks.keySet()) {
            minX = Math.min(minX, c.x());
            minY = Math.min(minY, c.y());
            minZ = Math.min(minZ, c.z());
            maxX = Math.max(maxX, c.x());
            maxY = Math.max(maxY, c.y());
            maxZ = Math.max(maxZ, c.z());
        }
        return new BlockCoord((minX + maxX) / 2, minY, (minZ + maxZ) / 2);
    }

    public synchronized Map<BlockCoord, String> mergedBlocks() {
        Map<BlockCoord, String> merged = new HashMap<>();
        for (Map<BlockCoord, String> layer : layers.values()) {
            merged.putAll(layer);
        }
        return Collections.unmodifiableMap(merged);
    }

    public synchronized Map<BlockCoord, String> mergedBlocksExcludingLayer(String excludeLayerId) {
        String cleanExclude = excludeLayerId == null ? null : excludeLayerId.trim();
        Map<BlockCoord, String> merged = new HashMap<>();
        for (Map.Entry<String, Map<BlockCoord, String>> entry : layers.entrySet()) {
            if (cleanExclude != null && cleanExclude.equals(entry.getKey())) {
                continue;
            }
            merged.putAll(entry.getValue());
        }
        return Collections.unmodifiableMap(merged);
    }

    /**
     * Collects selection-local voxels for hologram projection, optionally overlaying pending preview candidates.
     */
    public synchronized Map<BlockCoord, DisplayVoxel> collectDisplayVoxels(boolean includePendingPreviews) {
        Map<BlockCoord, String> committed = new HashMap<>();
        for (Map<BlockCoord, String> layer : layers.values()) {
            committed.putAll(layer);
        }

        if (!includePendingPreviews || pendingPreviews.isEmpty()) {
            Map<BlockCoord, DisplayVoxel> out = new HashMap<>(committed.size());
            for (Map.Entry<BlockCoord, String> e : committed.entrySet()) {
                out.put(e.getKey(), new DisplayVoxel(e.getValue(), false));
            }
            return Collections.unmodifiableMap(out);
        }

        Map<String, Map<BlockCoord, String>> effectiveLayers = new LinkedHashMap<>();
        for (Map.Entry<String, Map<BlockCoord, String>> e : layers.entrySet()) {
            effectiveLayers.put(e.getKey(), e.getValue());
        }
        for (PreviewCandidate candidate : pendingPreviews.values()) {
            if (candidate.baseRevision() == revision) {
                effectiveLayers.put(candidate.layerId(), candidate.proposedLayerBlocks());
            }
        }

        Map<BlockCoord, String> effectiveMerged = new HashMap<>();
        for (Map<BlockCoord, String> layer : effectiveLayers.values()) {
            effectiveMerged.putAll(layer);
        }

        Map<BlockCoord, DisplayVoxel> out = new HashMap<>(effectiveMerged.size());
        for (Map.Entry<BlockCoord, String> e : effectiveMerged.entrySet()) {
            String prev = committed.get(e.getKey());
            boolean isStaged = !Objects.equals(prev, e.getValue());
            out.put(e.getKey(), new DisplayVoxel(e.getValue(), isStaged));
        }
        return Collections.unmodifiableMap(out);
    }

    public synchronized SceneSummary summary() {
        Map<String, Integer> layerCounts = new LinkedHashMap<>();
        for (Map.Entry<String, Map<BlockCoord, String>> entry : layers.entrySet()) {
            layerCounts.put(entry.getKey(), entry.getValue().size());
        }
        Map<BlockCoord, String> merged = mergedBlocks();
        Map<String, Integer> rawPalette = new HashMap<>();
        for (String state : merged.values()) {
            rawPalette.merge(state, 1, Integer::sum);
        }
        Map<String, Integer> sortedPalette = new LinkedHashMap<>();
        rawPalette.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .forEach(e -> sortedPalette.put(e.getKey(), e.getValue()));

        return new SceneSummary(
                revision,
                List.copyOf(layers.keySet()),
                Collections.unmodifiableMap(layerCounts),
                merged.size(),
                Collections.unmodifiableMap(sortedPalette),
                undoStack.size(),
                redoStack.size(),
                List.copyOf(pendingPreviews.keySet())
        );
    }

    private void applyOp(VoxelOp op, Map<BlockCoord, String> target, RegionBox region, BlockCoord origin, SelectionState selection) {
        switch (op) {
            case VoxelOp.FillBox(BlockCoord from, BlockCoord to, String block) -> {
                String cleanBlock = validateBlockState(block);
                RegionBox box = RegionBox.fromCorners(from, to);
                for (int x = box.min().x(); x <= box.max().x(); x++) {
                    for (int y = box.min().y(); y <= box.max().y(); y++) {
                        for (int z = box.min().z(); z <= box.max().z(); z++) {
                            BlockCoord local = new BlockCoord(x, y, z);
                            validateWritable(local, region, origin, selection);
                            target.put(local, cleanBlock);
                        }
                    }
                }
            }
            case VoxelOp.HollowBox(BlockCoord from, BlockCoord to, String block) -> {
                String cleanBlock = validateBlockState(block);
                RegionBox box = RegionBox.fromCorners(from, to);
                for (int x = box.min().x(); x <= box.max().x(); x++) {
                    for (int y = box.min().y(); y <= box.max().y(); y++) {
                        for (int z = box.min().z(); z <= box.max().z(); z++) {
                            boolean onShell = x == box.min().x() || x == box.max().x()
                                    || y == box.min().y() || y == box.max().y()
                                    || z == box.min().z() || z == box.max().z();
                            if (!onShell) {
                                continue;
                            }
                            BlockCoord local = new BlockCoord(x, y, z);
                            validateWritable(local, region, origin, selection);
                            target.put(local, cleanBlock);
                        }
                    }
                }
            }
            case VoxelOp.SetBlock(BlockCoord pos, String block) -> {
                String cleanBlock = validateBlockState(block);
                validateWritable(pos, region, origin, selection);
                target.put(pos, cleanBlock);
            }
            case VoxelOp.ClearBox(BlockCoord from, BlockCoord to) -> {
                RegionBox box = RegionBox.fromCorners(from, to);
                for (int x = box.min().x(); x <= box.max().x(); x++) {
                    for (int y = box.min().y(); y <= box.max().y(); y++) {
                        for (int z = box.min().z(); z <= box.max().z(); z++) {
                            BlockCoord local = new BlockCoord(x, y, z);
                            validateWritable(local, region, origin, selection);
                            target.remove(local);
                        }
                    }
                }
            }
        }
    }

    private void validateWritable(BlockCoord local, RegionBox region, BlockCoord origin, SelectionState selection) {
        if (region != null) {
            if (local.x() < 0 || local.x() >= region.sizeX()
                    || local.y() < 0 || local.y() >= region.sizeY()
                    || local.z() < 0 || local.z() >= region.sizeZ()) {
                throw new AedixException(ErrorCode.OUT_OF_BOUNDS,
                        "Local coordinate " + local + " is outside selection size "
                                + region.sizeX() + "x" + region.sizeY() + "x" + region.sizeZ());
            }
        }
        if (selection != null && selection.writeLock().isPresent()) {
            BlockCoord world = toWorld(origin, local);
            if (!selection.isWritable(world)) {
                throw new AedixException(ErrorCode.WRITE_LOCKED,
                        "World coordinate " + world + " is outside the active write-lock region");
            }
        }
    }

    private void verifyDeltaWithinLock(
            Map<BlockCoord, String> before,
            Map<BlockCoord, String> after,
            RegionBox region,
            BlockCoord origin,
            SelectionState selection
    ) {
        if (region == null && (selection == null || selection.writeLock().isEmpty())) {
            return;
        }
        for (Map.Entry<BlockCoord, String> e : after.entrySet()) {
            if (!Objects.equals(before.get(e.getKey()), e.getValue())) {
                validateWritable(e.getKey(), region, origin, selection);
            }
        }
        for (BlockCoord k : before.keySet()) {
            if (!after.containsKey(k)) {
                validateWritable(k, region, origin, selection);
            }
        }
    }

    private static int countLayerDelta(Map<BlockCoord, String> before, Map<BlockCoord, String> after) {
        int diff = 0;
        for (Map.Entry<BlockCoord, String> e : after.entrySet()) {
            if (!Objects.equals(before.get(e.getKey()), e.getValue())) {
                diff++;
            }
        }
        for (BlockCoord k : before.keySet()) {
            if (!after.containsKey(k)) {
                diff++;
            }
        }
        return diff;
    }

    private static BlockCoord toWorld(BlockCoord origin, BlockCoord local) {
        return new BlockCoord(
                origin.x() + local.x(),
                origin.y() + local.y(),
                origin.z() + local.z()
        );
    }

    private void checkRevision(Long expectedRevision) {
        if (expectedRevision != null && expectedRevision != revision) {
            throw new AedixException(ErrorCode.STALE_REVISION,
                    "Expected scene revision " + expectedRevision + ", but current revision is " + revision);
        }
    }

    private static String requireOpId(String opId) {
        if (opId == null || opId.isBlank()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "op_id is required for side-effecting operations");
        }
        return opId.trim();
    }

    private static String requireLayerId(String layerId) {
        if (layerId == null || layerId.isBlank()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "layer_id is required");
        }
        return layerId.trim();
    }

    public static String normalizeBlockState(String block) {
        if (block == null || block.isBlank()) {
            throw new AedixException(ErrorCode.INVALID_BLOCK, "Block state cannot be empty");
        }
        String trimmed = block.trim();
        int bracketIdx = trimmed.indexOf('[');
        String idPart = bracketIdx >= 0 ? trimmed.substring(0, bracketIdx) : trimmed;
        if (!idPart.contains(":")) {
            trimmed = "minecraft:" + trimmed;
        }
        return validateBlockState(trimmed);
    }

    private static String validateBlockState(String block) {
        if (block == null || block.isBlank()) {
            throw new AedixException(ErrorCode.INVALID_BLOCK, "Block state cannot be empty");
        }
        String trimmed = block.trim();
        if (!BLOCK_STATE_PATTERN.matcher(trimmed).matches()) {
            throw new AedixException(ErrorCode.INVALID_BLOCK, "Invalid namespaced block state: " + trimmed);
        }
        return trimmed;
    }

    private void pushUndoSnapshot() {
        undoStack.push(deepCopyLayers(layers));
        while (undoStack.size() > MAX_UNDO_DEPTH) {
            undoStack.removeLast();
        }
    }

    private void restoreLayers(Map<String, Map<BlockCoord, String>> snapshot) {
        layers.clear();
        for (Map.Entry<String, Map<BlockCoord, String>> e : snapshot.entrySet()) {
            layers.put(e.getKey(), new HashMap<>(e.getValue()));
        }
    }

    private static Map<String, Map<BlockCoord, String>> deepCopyLayers(Map<String, Map<BlockCoord, String>> src) {
        Map<String, Map<BlockCoord, String>> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Map<BlockCoord, String>> e : src.entrySet()) {
            copy.put(e.getKey(), new HashMap<>(e.getValue()));
        }
        return copy;
    }

    private OpReceipt findExistingReceipt(String action, String cleanOpId) {
        return opReceipts.get(receiptKey(action, cleanOpId));
    }

    private static String receiptKey(String action, String cleanOpId) {
        return action + ":" + cleanOpId;
    }

    private void recordReceipt(String opId, String action, Map<String, Object> result) {
        opReceipts.put(receiptKey(action, opId), new OpReceipt(opId, action, revision, Collections.unmodifiableMap(new LinkedHashMap<>(result)), System.currentTimeMillis()));
    }
}
