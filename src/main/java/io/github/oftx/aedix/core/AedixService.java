package io.github.oftx.aedix.core;

import io.github.oftx.aedix.core.AedixException.ErrorCode;
import io.github.oftx.aedix.core.build.BuildPlanner;
import io.github.oftx.aedix.core.build.FillVolumeCoalescer;
import io.github.oftx.aedix.core.build.FillVolumeCoalescer.BuildVolume;
import io.github.oftx.aedix.core.build.RollbackStore;
import io.github.oftx.aedix.core.build.RollbackStore.RollbackSnapshot;
import io.github.oftx.aedix.core.config.AedixConfig;
import io.github.oftx.aedix.core.export.LitematicReader;
import io.github.oftx.aedix.core.export.LitematicWriter;
import io.github.oftx.aedix.core.geometry.AutoConnector;
import io.github.oftx.aedix.core.geometry.BlockStateUtil;
import io.github.oftx.aedix.core.hologram.HologramSettings;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.core.scene.VoxelScene;
import io.github.oftx.aedix.core.selection.SelectionManager;
import io.github.oftx.aedix.core.selection.SelectionState;
import io.github.oftx.aedix.core.terrain.TerrainSampler;
import io.github.oftx.aedix.core.terrain.TerrainSnapshot;
import io.github.oftx.aedix.core.terrain.WorldBlockScanner;
import io.github.oftx.aedix.world.WorldBuilder;
import io.github.oftx.aedix.world.WorldBuilder.BuildJobStatus;
import io.github.oftx.aedix.world.WorldReader;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntSupplier;

/**
 * Central application facade shared by MCP Server and in-game UI/command drivers.
 * Supports unconstrained freeform building anchored at {@code sceneOrigin} as well as
 * optional selection/write-lock constraints when explicitly configured by the player.
 */
public final class AedixService {

    private static final int DEFAULT_BLOCKS_PER_TICK = 8;
    private static final int DEFAULT_TERRAIN_RADIUS = 16;
    public static final long MAX_DIRECT_FILL_VOLUME = 16_777_216L; // 256^3 safety cap

    public record PlayerContext(
            boolean inWorld,
            String dimension,
            Optional<BlockCoord> position,
            String facing,
            Optional<BlockCoord> targetBlock
    ) {}

    private volatile AedixConfig config;
    private final SelectionManager selectionManager;
    private final VoxelScene voxelScene;
    private final HologramSettings hologramSettings;
    private final RollbackStore rollbackStore;
    private final WorldReader worldReader;
    private final WorldBuilder worldBuilder;
    private final MainThreadDispatcher dispatcher;
    private final Path schematicsDir;
    private final IntSupplier dataVersionSupplier;

    private volatile BlockCoord sceneOrigin;
    private final AtomicLong originVersion = new AtomicLong(0);

    public AedixService(AedixConfig initialConfig) {
        this(initialConfig, null, null, MainThreadDispatcher.direct(),
                Path.of("schematics"), () -> LitematicWriter.DEFAULT_DATA_VERSION);
    }

    public AedixService(AedixConfig initialConfig, WorldReader worldReader, MainThreadDispatcher dispatcher) {
        this(initialConfig, worldReader, null, dispatcher,
                Path.of("schematics"), () -> LitematicWriter.DEFAULT_DATA_VERSION);
    }

    public AedixService(
            AedixConfig initialConfig,
            WorldReader worldReader,
            WorldBuilder worldBuilder,
            MainThreadDispatcher dispatcher,
            Path schematicsDir,
            IntSupplier dataVersionSupplier
    ) {
        this.config = Objects.requireNonNull(initialConfig, "initialConfig").sanitized();
        this.selectionManager = new SelectionManager(() -> this.config.maxSelectionVolume());
        this.voxelScene = new VoxelScene();
        this.hologramSettings = new HologramSettings();
        this.rollbackStore = new RollbackStore();
        this.worldReader = worldReader;
        this.worldBuilder = worldBuilder;
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
        this.schematicsDir = Objects.requireNonNull(schematicsDir, "schematicsDir");
        this.dataVersionSupplier = Objects.requireNonNull(dataVersionSupplier, "dataVersionSupplier");
    }

    public AedixConfig config() {
        return config;
    }

    public void updateConfig(AedixConfig updated) {
        this.config = Objects.requireNonNull(updated, "updated").sanitized();
    }

    public SelectionManager selection() {
        return selectionManager;
    }

    public VoxelScene scene() {
        return voxelScene;
    }

    public HologramSettings hologram() {
        return hologramSettings;
    }

    public RollbackStore rollbacks() {
        return rollbackStore;
    }

    public WorldReader worldReader() {
        return worldReader;
    }

    public WorldBuilder worldBuilder() {
        return worldBuilder;
    }

    public MainThreadDispatcher dispatcher() {
        return dispatcher;
    }

    public Path schematicsDir() {
        return schematicsDir;
    }

    public long originVersion() {
        return originVersion.get();
    }

    /**
     * Returns the current world origin without auto-initializing if neither selection nor explicit origin is set.
     */
    public synchronized Optional<BlockCoord> currentSceneOrigin() {
        Optional<RegionBox> selRegion = selectionManager.snapshot().region();
        if (selRegion.isPresent()) {
            return Optional.of(selRegion.get().min());
        }
        return Optional.ofNullable(sceneOrigin);
    }

    /**
     * Resolves the effective world origin for local voxel coordinates (0, 0, 0).
     * Priority: active manual selection min -> explicit sceneOrigin -> auto-anchor at player crosshair/feet -> (0,0,0).
     */
    public synchronized BlockCoord effectiveOrigin() {
        Optional<RegionBox> selRegion = selectionManager.snapshot().region();
        if (selRegion.isPresent()) {
            return selRegion.get().min();
        }
        if (sceneOrigin != null) {
            return sceneOrigin;
        }
        BlockCoord anchored = new BlockCoord(0, 0, 0);
        if (worldReader != null) {
            PlayerContext ctx = readPlayerContext();
            if (ctx.targetBlock().isPresent()) {
                anchored = ctx.targetBlock().get();
            } else if (ctx.position().isPresent()) {
                anchored = ctx.position().get();
            }
        }
        sceneOrigin = anchored;
        originVersion.incrementAndGet();
        return anchored;
    }

    /**
     * Explicitly sets the world anchor origin for the scene. Clears any active manual selection so
     * the new origin takes effect cleanly, and rejects moves while a world build job is actively running.
     */
    public synchronized BlockCoord setSceneOrigin(BlockCoord newOrigin) {
        Objects.requireNonNull(newOrigin, "newOrigin");
        if (worldBuilder != null && worldBuilder.status().state() == WorldBuilder.JobState.RUNNING) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                    "Cannot move scene origin while a world build job is running");
        }
        if (selectionManager.snapshot().region().isPresent()) {
            selectionManager.clearAll();
        }
        this.sceneOrigin = newOrigin;
        this.originVersion.incrementAndGet();
        return newOrigin;
    }

    public synchronized BlockCoord moveSceneOriginBy(int dx, int dy, int dz) {
        BlockCoord cur = effectiveOrigin();
        return setSceneOrigin(new BlockCoord(cur.x() + dx, cur.y() + dy, cur.z() + dz));
    }

    public PlayerContext readPlayerContext() {
        if (worldReader == null) {
            return new PlayerContext(false, "", Optional.empty(), "south", Optional.empty());
        }
        return dispatcher.callOnMainThread(() -> {
            if (!worldReader.isWorldLoaded()) {
                return new PlayerContext(false, "", Optional.empty(), "south", Optional.empty());
            }
            return new PlayerContext(
                    true,
                    worldReader.currentDimensionId(),
                    worldReader.playerPosition(),
                    worldReader.playerFacing(),
                    worldReader.targetBlock(64.0)
            );
        }, config.mainThreadTimeoutMs());
    }

    public boolean isWorldLoaded() {
        if (worldReader == null) {
            return false;
        }
        return dispatcher.callOnMainThread(worldReader::isWorldLoaded, config.mainThreadTimeoutMs());
    }

    public String currentDimensionId() {
        if (worldReader == null) {
            return "";
        }
        return dispatcher.callOnMainThread(worldReader::currentDimensionId, config.mainThreadTimeoutMs());
    }

    public TerrainSnapshot sampleActiveSiteTerrain() {
        if (worldReader == null) {
            throw new AedixException(ErrorCode.NO_WORLD, "WorldReader is not bound");
        }
        return sampleSiteTerrain(worldReader, null);
    }

    public TerrainSnapshot sampleActiveSiteTerrain(WorldReader reader) {
        return sampleSiteTerrain(reader, null);
    }

    public TerrainSnapshot sampleSiteTerrain(RegionBox explicitRegion) {
        if (worldReader == null) {
            throw new AedixException(ErrorCode.NO_WORLD, "WorldReader is not bound");
        }
        return sampleSiteTerrain(worldReader, explicitRegion);
    }

    public TerrainSnapshot sampleSiteTerrain(WorldReader reader, RegionBox explicitRegion) {
        RegionBox targetRegion;
        if (explicitRegion != null) {
            targetRegion = explicitRegion;
        } else {
            SelectionState state = selectionManager.snapshot();
            if (state.region().isPresent()) {
                targetRegion = state.region().get();
            } else {
                BlockCoord center = effectiveOrigin();
                targetRegion = new RegionBox(
                        new BlockCoord(center.x() - DEFAULT_TERRAIN_RADIUS, center.y() - 48, center.z() - DEFAULT_TERRAIN_RADIUS),
                        new BlockCoord(center.x() + DEFAULT_TERRAIN_RADIUS, center.y() + 36, center.z() + DEFAULT_TERRAIN_RADIUS)
                );
            }
        }
        return dispatcher.callOnMainThread(() -> {
            if (!reader.isWorldLoaded()) {
                throw new AedixException(ErrorCode.NO_WORLD, "No Minecraft world is currently loaded");
            }
            return TerrainSampler.sample(reader, targetRegion);
        }, config.mainThreadTimeoutMs());
    }

    public WorldBlockScanner.ScanResult scanWorldBlocks(
            RegionBox region,
            boolean includeAir,
            boolean includeStates,
            Set<String> includeBlocks,
            Set<String> excludeBlocks,
            int maxBlocks
    ) {
        return scanWorldBlocks(region, includeAir, includeStates, includeBlocks, excludeBlocks,
                maxBlocks, false, io.github.oftx.aedix.core.terrain.ScanEncoder.Format.POINTS);
    }

    public WorldBlockScanner.ScanResult scanWorldBlocks(
            RegionBox region,
            boolean includeAir,
            boolean includeStates,
            Set<String> includeBlocks,
            Set<String> excludeBlocks,
            int maxBlocks,
            boolean surfaceOnly,
            io.github.oftx.aedix.core.terrain.ScanEncoder.Format format
    ) {
        if (worldReader == null) {
            throw new AedixException(ErrorCode.NO_WORLD, "WorldReader is not bound");
        }
        Objects.requireNonNull(region, "region");
        return dispatcher.callOnMainThread(() -> {
            if (!worldReader.isWorldLoaded()) {
                throw new AedixException(ErrorCode.NO_WORLD, "No Minecraft world is currently loaded");
            }
            return WorldBlockScanner.scan(
                    worldReader,
                    region,
                    includeAir,
                    includeStates,
                    includeBlocks,
                    excludeBlocks,
                    maxBlocks,
                    surfaceOnly,
                    format
            );
        }, config.mainThreadTimeoutMs());
    }

    /**
     * Samples terrain tightly around the current VoxelScene (with X/Z padding) for previews and linting
     * when no manual selection is active.
     */
    public TerrainSnapshot sampleTerrainAroundScene(int padXZ) {
        if (worldReader == null) {
            return null;
        }
        SelectionState sel = selectionManager.snapshot();
        if (sel.region().isPresent()) {
            return sampleSiteTerrain(worldReader, sel.region().get());
        }
        BlockCoord origin = effectiveOrigin();
        Map<BlockCoord, VoxelScene.DisplayVoxel> display = voxelScene.collectDisplayVoxels(true);
        if (display.isEmpty()) {
            return sampleSiteTerrain(worldReader, null);
        }
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (BlockCoord c : display.keySet()) {
            minX = Math.min(minX, c.x()); maxX = Math.max(maxX, c.x());
            minY = Math.min(minY, c.y()); maxY = Math.max(maxY, c.y());
            minZ = Math.min(minZ, c.z()); maxZ = Math.max(maxZ, c.z());
        }
        int pad = Math.max(0, Math.min(16, padXZ));
        RegionBox box = new RegionBox(
                new BlockCoord(origin.x() + minX - pad, origin.y() + minY - 48, origin.z() + minZ - pad),
                new BlockCoord(origin.x() + maxX + pad, origin.y() + maxY + 12, origin.z() + maxZ + pad)
        );
        return sampleSiteTerrain(worldReader, box);
    }

    public Map<String, Object> exportLitematic(String name, String author, String description, boolean tightBounds) {
        Map<BlockCoord, String> blocks = voxelScene.mergedBlocks();
        if (blocks.isEmpty()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "VoxelScene has no committed blocks to export");
        }
        SelectionState sel = selectionManager.snapshot();
        RegionBox region;
        Map<BlockCoord, String> normalizedBlocks;
        if (sel.region().isPresent()) {
            region = sel.region().get();
            normalizedBlocks = blocks;
        } else {
            BlockCoord origin = effectiveOrigin();
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (BlockCoord c : blocks.keySet()) {
                minX = Math.min(minX, c.x()); maxX = Math.max(maxX, c.x());
                minY = Math.min(minY, c.y()); maxY = Math.max(maxY, c.y());
                minZ = Math.min(minZ, c.z()); maxZ = Math.max(maxZ, c.z());
            }
            region = new RegionBox(
                    new BlockCoord(origin.x() + minX, origin.y() + minY, origin.z() + minZ),
                    new BlockCoord(origin.x() + maxX, origin.y() + maxY, origin.z() + maxZ)
            );
            Map<BlockCoord, String> shifted = new LinkedHashMap<>(blocks.size());
            for (Map.Entry<BlockCoord, String> e : blocks.entrySet()) {
                BlockCoord c = e.getKey();
                shifted.put(new BlockCoord(c.x() - minX, c.y() - minY, c.z() - minZ), e.getValue());
            }
            normalizedBlocks = shifted;
        }

        try {
            LitematicWriter.ExportResult result = LitematicWriter.writeToFile(
                    schematicsDir,
                    name,
                    author,
                    description,
                    region,
                    normalizedBlocks,
                    tightBounds,
                    dataVersionSupplier.getAsInt()
            );
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("exported", true);
            out.put("file_name", result.fileName());
            out.put("path", result.filePath().toAbsolutePath().toString());
            out.put("size_bytes", result.sizeBytes());
            out.put("dimensions", List.of(result.sizeX(), result.sizeY(), result.sizeZ()));
            out.put("total_blocks", result.totalBlocks());
            out.put("palette_size", result.paletteSize());
            return out;
        } catch (IOException ex) {
            throw new AedixException(ErrorCode.INTERNAL_ERROR, "Failed to write .litematic file: " + ex.getMessage());
        }
    }

    /**
     * Imports a standard Litematica {@code .litematic} file from {@code schematicsDir} into a named VoxelScene layer.
     * Stages via previewBlockMap and optionally commits immediately.
     */
    public Map<String, Object> importLitematic(
            String name,
            String layerId,
            BlockCoord offset,
            boolean replaceLayer,
            String opId,
            Long expectedRevision,
            boolean autoCommit
    ) {
        try {
            LitematicReader.ImportData imported = LitematicReader.readFromSchematicsDir(schematicsDir, name, offset);
            String targetLayer = (layerId == null || layerId.isBlank()) ? "imported" : layerId.trim();
            String effectiveOpId = (opId == null || opId.isBlank())
                    ? "import-litematic-" + System.nanoTime()
                    : opId.trim();
            SelectionState sel = selectionManager.snapshot();
            BlockCoord origin = effectiveOrigin();

            Map<String, Object> staged = new LinkedHashMap<>(voxelScene.previewBlockMap(
                    effectiveOpId,
                    expectedRevision,
                    targetLayer,
                    replaceLayer,
                    imported.blocks(),
                    sel,
                    origin,
                    "import_litematic",
                    List.of()
            ));

            if (autoCommit) {
                String previewId = String.valueOf(staged.get("preview_id"));
                Map<String, Object> committed = voxelScene.commitPreview(
                        effectiveOpId + ":commit", previewId, voxelScene.revision(), sel, origin
                );
                staged.put("committed", true);
                staged.put("scene_revision", committed.get("scene_revision"));
            } else {
                staged.put("committed", false);
            }

            staged.put("imported", true);
            staged.put("file_name", imported.fileName());
            staged.put("path", imported.filePath().toAbsolutePath().toString());
            staged.put("schematic_name", imported.name());
            staged.put("author", imported.author());
            staged.put("region_count", imported.regionCount());
            staged.put("dimensions", List.of(imported.sizeX(), imported.sizeY(), imported.sizeZ()));
            staged.put("total_blocks", imported.totalBlocks());
            staged.put("palette_size", imported.paletteSize());
            staged.put("origin", List.of(origin.x(), origin.y(), origin.z()));
            return staged;
        } catch (IOException ex) {
            throw new AedixException(ErrorCode.INTERNAL_ERROR, "Failed to read .litematic file: " + ex.getMessage());
        }
    }

    /**
     * Scans a 3D region of the live Minecraft world and imports its non-air blocks into a VoxelScene layer
     * for non-destructive editing, transformation, re-export, or renovation.
     */
    public Map<String, Object> importWorldRegion(
            RegionBox region,
            String layerId,
            boolean includeStates,
            Set<String> includeBlocks,
            Set<String> excludeBlocks,
            boolean rebaseOriginToMin,
            boolean replaceLayer,
            String opId,
            Long expectedRevision,
            boolean autoCommit
    ) {
        Objects.requireNonNull(region, "region");
        WorldBlockScanner.ScanResult scan = scanWorldBlocks(
                region,
                false,
                includeStates,
                includeBlocks,
                excludeBlocks,
                WorldBlockScanner.HARD_MAX_BLOCKS
        );
        if (scan.blocks().isEmpty()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                    "No matching non-air blocks found in world region " + region.min() + ".." + region.max());
        }

        if (rebaseOriginToMin) {
            setSceneOrigin(region.min());
        }
        BlockCoord origin = effectiveOrigin();
        Map<BlockCoord, String> localBlocks = new LinkedHashMap<>(scan.blocks().size());
        List<String> palette = scan.palette();
        for (List<Integer> entry : scan.blocks()) {
            int wx = entry.get(0);
            int wy = entry.get(1);
            int wz = entry.get(2);
            int pIdx = entry.get(3);
            if (pIdx >= 0 && pIdx < palette.size()) {
                localBlocks.put(new BlockCoord(wx - origin.x(), wy - origin.y(), wz - origin.z()), palette.get(pIdx));
            }
        }

        String targetLayer = (layerId == null || layerId.isBlank()) ? "world_import" : layerId.trim();
        String effectiveOpId = (opId == null || opId.isBlank())
                ? "import-world-" + System.nanoTime()
                : opId.trim();
        SelectionState sel = selectionManager.snapshot();

        Map<String, Object> staged = new LinkedHashMap<>(voxelScene.previewBlockMap(
                effectiveOpId,
                expectedRevision,
                targetLayer,
                replaceLayer,
                localBlocks,
                sel,
                origin,
                "import_world_region",
                scan.truncated() ? List.of("World scan reached max_blocks cap; partial region imported.") : List.of()
        ));

        if (autoCommit) {
            String previewId = String.valueOf(staged.get("preview_id"));
            Map<String, Object> committed = voxelScene.commitPreview(
                    effectiveOpId + ":commit", previewId, voxelScene.revision(), sel, origin
            );
            staged.put("committed", true);
            staged.put("scene_revision", committed.get("scene_revision"));
        } else {
            staged.put("committed", false);
        }

        staged.put("imported", true);
        staged.put("dimension", scan.dimensionId());
        staged.put("origin", List.of(origin.x(), origin.y(), origin.z()));
        staged.put("imported_blocks", localBlocks.size());
        staged.put("palette_size", palette.size());
        staged.put("truncated", scan.truncated());
        return staged;
    }

    public Map<String, Object> transformScene(
            String opId,
            Long expectedRevision,
            int rotateYDegrees,
            String mirrorAxis,
            BlockCoord translation,
            BlockCoord explicitPivot
    ) {
        String effectiveOpId = (opId == null || opId.isBlank())
                ? "transform-scene-" + System.nanoTime()
                : opId.trim();
        return voxelScene.transformAllLayers(
                effectiveOpId,
                expectedRevision,
                rotateYDegrees,
                mirrorAxis,
                translation,
                explicitPivot,
                selectionManager.snapshot(),
                effectiveOrigin()
        );
    }

    public record AutoConnectWithWorldResult(
            AutoConnector.AutoConnectResult result,
            int worldNeighborsSampled,
            int worldNeighborsUpdated
    ) {
    }

    /**
     * Samples live-world blocks at the given scene-local coordinates in a single main-thread batch.
     * Gracefully returns an empty map when no world is loaded (e.g. headless/unit tests).
     */
    public Map<BlockCoord, String> sampleWorldNeighbors(Set<BlockCoord> localCoords, BlockCoord origin) {
        if (localCoords == null || localCoords.isEmpty() || worldReader == null) {
            return Map.of();
        }
        BlockCoord safeOrigin = origin == null ? new BlockCoord(0, 0, 0) : origin;
        return dispatcher.callOnMainThread(() -> {
            if (!worldReader.isWorldLoaded()) {
                return Map.of();
            }
            return readWorldBlocksOnMainThread(localCoords, safeOrigin);
        }, config.mainThreadTimeoutMs());
    }

    private Map<BlockCoord, String> readWorldBlocksOnMainThread(Set<BlockCoord> localCoords, BlockCoord origin) {
        int minY = worldReader.minBuildY();
        int maxY = worldReader.maxBuildY();
        Map<BlockCoord, String> sampled = new HashMap<>();
        for (BlockCoord local : localCoords) {
            BlockCoord worldPos = new BlockCoord(
                    origin.x() + local.x(),
                    origin.y() + local.y(),
                    origin.z() + local.z()
            );
            if (worldPos.y() < minY || worldPos.y() > maxY || !worldReader.isChunkLoaded(worldPos)) {
                continue;
            }
            String state = worldReader.getBlockStateString(worldPos);
            if (state != null && !state.isBlank() && !BlockStateUtil.isAir(state)) {
                sampled.put(local, state);
            }
        }
        return sampled;
    }

    /**
     * Runs {@link AutoConnector} over {@code targetBlocks} with strict context precedence:
     * {@code targetBlocks > sceneContext > liveWorldNeighbors}.
     */
    public AutoConnectWithWorldResult autoConnectBlocks(
            Map<BlockCoord, String> targetBlocks,
            Map<BlockCoord, String> sceneContext,
            RegionBox selectionRegion,
            BlockCoord origin,
            boolean includeWorldNeighbors,
            boolean preserveExplicitStates
    ) {
        return autoConnectBlocks(
                targetBlocks,
                sceneContext,
                selectionManager.snapshot(),
                origin,
                includeWorldNeighbors,
                includeWorldNeighbors,
                preserveExplicitStates
        );
    }

    /**
     * Runs {@link AutoConnector} over {@code targetBlocks} with optional 2-hop bidirectional
     * live-world neighbor sampling and updating.
     */
    public AutoConnectWithWorldResult autoConnectBlocks(
            Map<BlockCoord, String> targetBlocks,
            Map<BlockCoord, String> sceneContext,
            SelectionState selectionState,
            BlockCoord origin,
            boolean includeWorldNeighbors,
            boolean updateWorldNeighbors,
            boolean preserveExplicitStates
    ) {
        BlockCoord safeOrigin = origin == null ? new BlockCoord(0, 0, 0) : origin;
        boolean doBidirectional = includeWorldNeighbors && updateWorldNeighbors;
        Map<BlockCoord, String> worldNeighbors = Map.of();
        Map<BlockCoord, String> connectableHop1 = Map.of();

        if (includeWorldNeighbors && worldReader != null && targetBlocks != null && !targetBlocks.isEmpty()) {
            Set<BlockCoord> hop1Coords = doBidirectional
                    ? AutoConnector.collectBoundaryWorldNeighborCoords(targetBlocks, sceneContext)
                    : AutoConnector.collectWorldNeighborCoords(targetBlocks, sceneContext);
            if (!hop1Coords.isEmpty()) {
                RegionBox selRegion = selectionState == null ? null : selectionState.region().orElse(null);
                RegionBox writeLock = selectionState == null ? null : selectionState.writeLock().orElse(null);
                var sampled = dispatcher.callOnMainThread(() -> sampleTwoHopOnMainThread(
                        hop1Coords, targetBlocks, sceneContext, selRegion, writeLock, safeOrigin, doBidirectional
                ), config.mainThreadTimeoutMs());
                worldNeighbors = sampled.allWorldNeighbors();
                connectableHop1 = sampled.connectableHop1();
            }
        }

        return runAutoConnectWithSampledWorld(
                targetBlocks,
                sceneContext,
                selectionState == null ? null : selectionState.region().orElse(null),
                worldNeighbors,
                connectableHop1,
                preserveExplicitStates
        );
    }

    private record TwoHopWorldSample(
            Map<BlockCoord, String> allWorldNeighbors,
            Map<BlockCoord, String> connectableHop1
    ) {
    }

    private TwoHopWorldSample sampleTwoHopOnMainThread(
            Set<BlockCoord> hop1Coords,
            Map<BlockCoord, String> targetBlocks,
            Map<BlockCoord, String> sceneContext,
            RegionBox selRegion,
            RegionBox writeLock,
            BlockCoord origin,
            boolean doBidirectional
    ) {
        if (!worldReader.isWorldLoaded()) {
            return new TwoHopWorldSample(Map.of(), Map.of());
        }
        Map<BlockCoord, String> allWorld = new HashMap<>(readWorldBlocksOnMainThread(hop1Coords, origin));
        if (!doBidirectional || allWorld.isEmpty()) {
            return new TwoHopWorldSample(allWorld, Map.of());
        }

        Map<BlockCoord, String> connectableHop1 = new LinkedHashMap<>();
        for (Map.Entry<BlockCoord, String> e : allWorld.entrySet()) {
            if (!AutoConnector.isBidirectionalWorldConnectable(e.getValue())) {
                continue;
            }
            BlockCoord local = e.getKey();
            BlockCoord worldPos = new BlockCoord(
                    origin.x() + local.x(),
                    origin.y() + local.y(),
                    origin.z() + local.z()
            );
            if (selRegion != null && !selRegion.contains(worldPos)) {
                continue;
            }
            if (writeLock != null && !writeLock.contains(worldPos)) {
                continue;
            }
            connectableHop1.put(local, e.getValue());
        }
        if (connectableHop1.isEmpty()) {
            return new TwoHopWorldSample(allWorld, Map.of());
        }

        // Hop 2: sample 6-neighbors around each connectable Hop-1 world block so far-side connections are preserved
        Set<BlockCoord> hop2Coords = new java.util.LinkedHashSet<>();
        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (BlockCoord pos : connectableHop1.keySet()) {
            for (int[] d : dirs) {
                BlockCoord nb = new BlockCoord(pos.x() + d[0], pos.y() + d[1], pos.z() + d[2]);
                if (!allWorld.containsKey(nb)
                        && !targetBlocks.containsKey(nb)
                        && (sceneContext == null || !sceneContext.containsKey(nb))) {
                    hop2Coords.add(nb);
                }
            }
        }
        if (!hop2Coords.isEmpty()) {
            allWorld.putAll(readWorldBlocksOnMainThread(hop2Coords, origin));
        }
        return new TwoHopWorldSample(allWorld, connectableHop1);
    }

    private AutoConnectWithWorldResult runAutoConnectWithSampledWorld(
            Map<BlockCoord, String> targetBlocks,
            Map<BlockCoord, String> sceneContext,
            RegionBox selectionRegion,
            Map<BlockCoord, String> worldNeighbors,
            Map<BlockCoord, String> connectableHop1,
            boolean preserveExplicitStates
    ) {
        Map<BlockCoord, String> combinedContext = new HashMap<>(worldNeighbors);
        if (sceneContext != null) {
            combinedContext.putAll(sceneContext);
        }
        AutoConnector.AutoConnectResult fixedTarget = AutoConnector.connect(
                targetBlocks,
                combinedContext,
                selectionRegion,
                preserveExplicitStates
        );

        if (connectableHop1 == null || connectableHop1.isEmpty()) {
            return new AutoConnectWithWorldResult(fixedTarget, worldNeighbors.size(), 0);
        }

        // Pass B: recalculate affected Hop-1 world neighbors against updated target blocks + Hop-2 world context
        Map<BlockCoord, String> postTargetContext = new HashMap<>(combinedContext);
        postTargetContext.putAll(fixedTarget.updatedLayerBlocks());
        AutoConnector.AutoConnectResult fixedWorld = AutoConnector.connect(
                connectableHop1,
                postTargetContext,
                selectionRegion,
                false
        );

        Map<BlockCoord, String> merged = new LinkedHashMap<>(fixedTarget.updatedLayerBlocks());
        int worldUpdated = 0;
        int extraStairs = 0;
        int extraFences = 0;
        int extraWalls = 0;
        int extraPanes = 0;
        int extraChests = 0;
        for (Map.Entry<BlockCoord, String> e : connectableHop1.entrySet()) {
            BlockCoord pos = e.getKey();
            String oldCanonical = BlockStateUtil.parse(e.getValue()).serialize();
            String newState = fixedWorld.updatedLayerBlocks().get(pos);
            if (newState == null || Objects.equals(oldCanonical, newState)) {
                continue;
            }
            merged.put(pos, newState);
            worldUpdated++;
            if (BlockStateUtil.isStairs(newState)) extraStairs++;
            else if (BlockStateUtil.isFence(newState)) extraFences++;
            else if (BlockStateUtil.isWall(newState)) extraWalls++;
            else if (BlockStateUtil.isPaneOrBars(newState)) extraPanes++;
            else if (BlockStateUtil.isDoubleChestCapable(newState)) extraChests++;
        }

        if (worldUpdated == 0) {
            return new AutoConnectWithWorldResult(fixedTarget, worldNeighbors.size(), 0);
        }

        AutoConnector.AutoConnectResult combinedResult = new AutoConnector.AutoConnectResult(
                merged,
                fixedTarget.stairsUpdated() + extraStairs,
                fixedTarget.fencesUpdated() + extraFences,
                fixedTarget.wallsUpdated() + extraWalls,
                fixedTarget.panesUpdated() + extraPanes,
                fixedTarget.doorsCompleted(),
                fixedTarget.chestsUpdated() + extraChests
        );
        return new AutoConnectWithWorldResult(combinedResult, worldNeighbors.size(), worldUpdated);
    }

    public Map<String, Object> applyToWorld(Long expectedRevision, Integer blocksPerTick) {
        return applyToWorld(expectedRevision, blocksPerTick, false, false, false);
    }

    public Map<String, Object> applyToWorld(
            Long expectedRevision,
            Integer blocksPerTick,
            boolean autoConnect,
            boolean includeWorldNeighbors
    ) {
        return applyToWorld(expectedRevision, blocksPerTick, autoConnect, includeWorldNeighbors, includeWorldNeighbors);
    }

    public Map<String, Object> applyToWorld(
            Long expectedRevision,
            Integer blocksPerTick,
            boolean autoConnect,
            boolean includeWorldNeighbors,
            boolean updateWorldNeighbors
    ) {
        if (worldReader == null || worldBuilder == null) {
            throw new AedixException(ErrorCode.NO_WORLD, "WorldBuilder is not bound in this environment");
        }
        if (expectedRevision != null && expectedRevision != voxelScene.revision()) {
            throw new AedixException(ErrorCode.STALE_REVISION,
                    "Expected scene revision " + expectedRevision + ", but current revision is " + voxelScene.revision());
        }

        SelectionState sel = selectionManager.snapshot();
        BlockCoord origin = effectiveOrigin();
        Map<BlockCoord, String> blocks = voxelScene.mergedBlocks();
        int rate = blocksPerTick == null ? 0 : Math.max(1, Math.min(64, blocksPerTick));
        boolean doBidirectional = includeWorldNeighbors && updateWorldNeighbors;

        return dispatcher.callOnMainThread(() -> {
            if (!worldReader.isWorldLoaded() || !worldBuilder.isAvailable()) {
                throw new AedixException(ErrorCode.NO_WORLD, "No Minecraft world is currently loaded");
            }
            Map<BlockCoord, String> effectiveBlocks = blocks;
            int statesFixed = 0;
            int worldNeighborsSampled = 0;
            int worldNeighborsUpdated = 0;
            if (autoConnect && !blocks.isEmpty()) {
                TwoHopWorldSample sample = new TwoHopWorldSample(Map.of(), Map.of());
                if (includeWorldNeighbors) {
                    Set<BlockCoord> hop1 = doBidirectional
                            ? AutoConnector.collectBoundaryWorldNeighborCoords(blocks, blocks)
                            : AutoConnector.collectWorldNeighborCoords(blocks, blocks);
                    if (!hop1.isEmpty()) {
                        sample = sampleTwoHopOnMainThread(
                                hop1,
                                blocks,
                                blocks,
                                sel.region().orElse(null),
                                sel.writeLock().orElse(null),
                                origin,
                                doBidirectional
                        );
                    }
                }
                AutoConnectWithWorldResult ac = runAutoConnectWithSampledWorld(
                        blocks,
                        blocks,
                        sel.region().orElse(null),
                        sample.allWorldNeighbors(),
                        sample.connectableHop1(),
                        true
                );
                effectiveBlocks = ac.result().updatedLayerBlocks();
                statesFixed = ac.result().totalUpdated();
                worldNeighborsSampled = ac.worldNeighborsSampled();
                worldNeighborsUpdated = ac.worldNeighborsUpdated();
            }

            BuildPlanner.BuildPlan plan = BuildPlanner.plan(sel, origin, effectiveBlocks, worldReader);
            String snapshotId = "";
            if (!plan.originalBlocks().isEmpty()) {
                RollbackSnapshot snap = rollbackStore.record(worldReader.currentDimensionId(), plan.originalBlocks());
                snapshotId = snap.snapshotId();
            }
            BuildJobStatus job = worldBuilder.submitBuild(plan.placements(), rate);

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("job_id", job.jobId());
            out.put("state", job.state().name());
            out.put("snapshot_id", snapshotId);
            out.put("origin", List.of(origin.x(), origin.y(), origin.z()));
            out.put("queued_blocks", plan.placements().size());
            out.put("skipped_matching", plan.skippedMatching());
            if (plan.skippedUnloaded() > 0) {
                out.put("skipped_unloaded", plan.skippedUnloaded());
            }
            if (autoConnect) {
                out.put("auto_connected", true);
                out.put("auto_connect_states_fixed", statesFixed);
                out.put("include_world_neighbors", includeWorldNeighbors);
                out.put("update_world_neighbors", doBidirectional);
                out.put("world_neighbors_sampled", worldNeighborsSampled);
                out.put("world_neighbors_updated", worldNeighborsUpdated);
            }
            out.put("blocks_per_tick", worldBuilder.commandsPerTick());
            out.put("tick_interval", worldBuilder.tickInterval());
            out.put("backend", worldBuilder.backendId());
            out.put("message", job.message());
            return out;
        }, config.mainThreadTimeoutMs());
    }

    public Map<String, Object> rollbackWorldBuild(String snapshotId, Integer blocksPerTick) {
        if (worldReader == null || worldBuilder == null) {
            throw new AedixException(ErrorCode.NO_WORLD, "WorldBuilder is not bound in this environment");
        }
        RollbackSnapshot snap = rollbackStore.find(snapshotId)
                .orElseThrow(() -> new AedixException(ErrorCode.INVALID_ARGUMENT,
                        snapshotId == null || snapshotId.isBlank()
                                ? "No rollback snapshot available"
                                : "Rollback snapshot not found: " + snapshotId));
        int rate = blocksPerTick == null ? 0 : Math.max(1, Math.min(64, blocksPerTick));

        return dispatcher.callOnMainThread(() -> {
            if (!worldReader.isWorldLoaded() || !worldBuilder.isAvailable()) {
                throw new AedixException(ErrorCode.NO_WORLD, "No Minecraft world is currently loaded");
            }
            String currentDim = worldReader.currentDimensionId();
            if (!snap.dimensionId().isEmpty() && !snap.dimensionId().equals(currentDim)) {
                throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                        "Rollback snapshot " + snap.snapshotId() + " belongs to dimension "
                                + snap.dimensionId() + ", but current dimension is " + currentDim);
            }
            io.github.oftx.aedix.core.build.RollbackPlanner.RollbackPlan plan =
                    io.github.oftx.aedix.core.build.RollbackPlanner.plan(snap.originalBlocks(), worldReader);
            BuildJobStatus job = worldBuilder.submitVolumes(plan.volumes(), plan.blocksToRestore(), rate);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("job_id", job.jobId());
            out.put("state", job.state().name());
            out.put("snapshot_id", snap.snapshotId());
            out.put("restored_blocks", plan.blocksToRestore());
            out.put("skipped_matching", plan.skippedMatching());
            if (plan.skippedUnloaded() > 0) {
                out.put("skipped_unloaded", plan.skippedUnloaded());
            }
            out.put("total_commands", plan.volumes().size());
            out.put("air_wipe_commands", plan.airWipeVolumes());
            out.put("non_air_commands", plan.nonAirVolumes());
            out.put("blocks_per_tick", worldBuilder.commandsPerTick());
            out.put("tick_interval", worldBuilder.tickInterval());
            out.put("message", job.message());
            return out;
        }, config.mainThreadTimeoutMs());
    }

    public Map<String, Object> fillWorldBox(
            RegionBox region,
            String blockState,
            Integer maxFillVolume,
            Integer commandsPerTick,
            boolean dryRun
    ) {
        if (worldReader == null || worldBuilder == null) {
            throw new AedixException(ErrorCode.NO_WORLD, "WorldBuilder is not bound in this environment");
        }
        Objects.requireNonNull(region, "region");
        long totalBlocks = region.volume();
        if (totalBlocks > MAX_DIRECT_FILL_VOLUME) {
            throw new AedixException(ErrorCode.OUT_OF_BOUNDS,
                    "Direct fill volume " + totalBlocks + " exceeds safety cap of " + MAX_DIRECT_FILL_VOLUME + " blocks");
        }

        String rawBlock = (blockState == null || blockState.isBlank()) ? "minecraft:air" : blockState;
        String cleanBlock = VoxelScene.normalizeBlockState(rawBlock);

        SelectionState sel = selectionManager.snapshot();
        if (sel.writeLock().isPresent()) {
            RegionBox lock = sel.writeLock().get();
            if (!lock.contains(region.min()) || !lock.contains(region.max())) {
                throw new AedixException(ErrorCode.WRITE_LOCKED,
                        "Fill region " + region.min() + ".." + region.max()
                                + " extends outside active write-lock " + lock.min() + ".." + lock.max());
            }
        }

        int effectiveMaxVol = maxFillVolume == null
                ? FillVolumeCoalescer.VANILLA_MAX_FILL_VOLUME
                : Math.max(1, Math.min(FillVolumeCoalescer.VANILLA_MAX_FILL_VOLUME, maxFillVolume));
        String baseId = cleanBlock.contains("[") ? cleanBlock.substring(0, cleanBlock.indexOf('[')) : cleanBlock;
        boolean topDown = "minecraft:air".equals(baseId)
                || "minecraft:cave_air".equals(baseId)
                || "minecraft:void_air".equals(baseId);
        int rate = commandsPerTick == null ? 0 : Math.max(1, Math.min(64, commandsPerTick));

        List<BuildVolume> volumes = FillVolumeCoalescer.splitBox(region, cleanBlock, effectiveMaxVol, topDown);

        return dispatcher.callOnMainThread(() -> {
            if (!worldReader.isWorldLoaded() || (!dryRun && !worldBuilder.isAvailable())) {
                throw new AedixException(ErrorCode.NO_WORLD, "No Minecraft world is currently loaded");
            }

            int unloadedVolumes = 0;
            for (BuildVolume vol : volumes) {
                if (!isVolumeChunksLoaded(vol, worldReader)) {
                    unloadedVolumes++;
                }
            }

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("dry_run", dryRun);
            out.put("block", cleanBlock);
            out.put("min", List.of(region.min().x(), region.min().y(), region.min().z()));
            out.put("max", List.of(region.max().x(), region.max().y(), region.max().z()));
            out.put("size", List.of(region.sizeX(), region.sizeY(), region.sizeZ()));
            out.put("total_blocks", totalBlocks);
            out.put("total_commands", volumes.size());
            out.put("max_fill_volume", effectiveMaxVol);
            out.put("order", topDown ? "top_down" : "bottom_up");
            out.put("rollback_recorded", false);
            if (unloadedVolumes > 0) {
                out.put("unloaded_volumes", unloadedVolumes);
            }

            if (dryRun) {
                out.put("state", "DRY_RUN");
                out.put("sample_commands", volumes.stream().limit(3).map(BuildVolume::toVanillaCommand).toList());
                out.put("message", "Dry-run: " + totalBlocks + " blocks split into "
                        + volumes.size() + " direct fill commands (max " + effectiveMaxVol + " blocks/cmd)"
                        + (unloadedVolumes > 0 ? " [" + unloadedVolumes + " currently in unloaded chunks]" : ""));
                return out;
            }

            BuildJobStatus job = worldBuilder.submitVolumes(volumes, (int) totalBlocks, rate);
            out.put("job_id", job.jobId());
            out.put("state", job.state().name());
            out.put("blocks_per_tick", worldBuilder.commandsPerTick());
            out.put("tick_interval", worldBuilder.tickInterval());
            out.put("backend", worldBuilder.backendId());
            out.put("message", job.message());
            return out;
        }, config.mainThreadTimeoutMs());
    }

    private static boolean isVolumeChunksLoaded(BuildVolume vol, WorldReader reader) {
        int minCx = vol.min().x() >> 4;
        int maxCx = vol.max().x() >> 4;
        int minCz = vol.min().z() >> 4;
        int maxCz = vol.max().z() >> 4;
        int sampleY = vol.min().y();
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                if (!reader.isChunkLoaded(new BlockCoord(cx << 4, sampleY, cz << 4))) {
                    return false;
                }
            }
        }
        return true;
    }

    public BuildJobStatus worldBuildStatus() {
        return worldBuilder == null ? BuildJobStatus.idle() : worldBuilder.status();
    }

    public BuildJobStatus cancelWorldBuild() {
        return worldBuilder == null ? BuildJobStatus.idle() : worldBuilder.cancelBuild();
    }
}
