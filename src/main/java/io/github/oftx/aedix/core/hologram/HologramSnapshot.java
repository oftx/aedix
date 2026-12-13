package io.github.oftx.aedix.core.hologram;

import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.core.scene.VoxelScene;
import io.github.oftx.aedix.core.selection.SelectionState;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Immutable cached snapshot of projected voxels in world coordinates, filtered by current slice settings.
 */
public final class HologramSnapshot {

    public static final HologramSnapshot EMPTY = new HologramSnapshot(
            -1L, -1L, -1L, null, Map.of(), 0
    );

    private final long selectionRevision;
    private final long sceneMutationVersion;
    private final long settingsVersion;
    private final RegionBox region;
    private final Map<BlockCoord, HologramVoxel> voxels;
    private final int stagedPreviewCount;

    public HologramSnapshot(
            long selectionRevision,
            long sceneMutationVersion,
            long settingsVersion,
            RegionBox region,
            Map<BlockCoord, HologramVoxel> voxels,
            int stagedPreviewCount
    ) {
        this.selectionRevision = selectionRevision;
        this.sceneMutationVersion = sceneMutationVersion;
        this.settingsVersion = settingsVersion;
        this.region = region;
        this.voxels = Collections.unmodifiableMap(voxels);
        this.stagedPreviewCount = stagedPreviewCount;
    }

    public boolean matches(long selectionRevision, long sceneMutationVersion, long settingsVersion) {
        return this.selectionRevision == selectionRevision
                && this.sceneMutationVersion == sceneMutationVersion
                && this.settingsVersion == settingsVersion;
    }

    public RegionBox region() {
        return region;
    }

    public Map<BlockCoord, HologramVoxel> voxels() {
        return voxels;
    }

    public int stagedPreviewCount() {
        return stagedPreviewCount;
    }

    public boolean isEmpty() {
        return voxels.isEmpty();
    }

    public HologramVoxel get(BlockCoord worldPos) {
        return voxels.get(worldPos);
    }

    public static HologramSnapshot build(
            SelectionState selection,
            VoxelScene scene,
            HologramSettings settings
    ) {
        BlockCoord origin = selection != null && selection.region().isPresent()
                ? selection.region().get().min()
                : null;
        return build(selection, origin, 0L, scene, settings);
    }

    public static HologramSnapshot build(
            SelectionState selection,
            BlockCoord worldOrigin,
            long originVersion,
            VoxelScene scene,
            HologramSettings settings
    ) {
        long selRev = (selection != null ? selection.revision() : 0L) ^ (originVersion * 31L);
        long sceneVer = scene.mutationVersion();
        long setVer = settings.version();

        RegionBox region = selection != null ? selection.region().orElse(null) : null;
        BlockCoord effectiveOrigin = region != null ? region.min() : worldOrigin;

        if (!settings.enabled() || effectiveOrigin == null) {
            return new HologramSnapshot(selRev, sceneVer, setVer, region, Map.of(), 0);
        }

        Map<BlockCoord, VoxelScene.DisplayVoxel> localVoxels = scene.collectDisplayVoxels(settings.showPendingPreviews());
        if (localVoxels.isEmpty()) {
            return new HologramSnapshot(selRev, sceneVer, setVer, region, Map.of(), 0);
        }

        Map<BlockCoord, HologramVoxel> worldMap = new HashMap<>(localVoxels.size());
        int stagedCount = 0;
        int ox = effectiveOrigin.x();
        int oy = effectiveOrigin.y();
        int oz = effectiveOrigin.z();

        for (Map.Entry<BlockCoord, VoxelScene.DisplayVoxel> entry : localVoxels.entrySet()) {
            BlockCoord local = entry.getKey();
            int wy = oy + local.y();
            if (!settings.acceptsWorldY(wy)) {
                continue;
            }
            BlockCoord world = new BlockCoord(ox + local.x(), wy, oz + local.z());
            VoxelScene.DisplayVoxel dv = entry.getValue();
            if (dv.stagedPreview()) {
                stagedCount++;
            }
            worldMap.put(world, new HologramVoxel(world, dv.blockState(), dv.stagedPreview()));
        }

        return new HologramSnapshot(selRev, sceneVer, setVer, region, worldMap, stagedCount);
    }

    /**
     * Classifies the visual difference between a projected hologram block state and the real world block state.
     */
    public static DiffKind classifyDiff(String hologramState, String worldState) {
        boolean holoAir = isAirState(hologramState);
        boolean worldAir = isAirState(worldState);
        if (holoAir && worldAir) {
            return DiffKind.MATCH;
        }
        if (holoAir) {
            return DiffKind.EXTRA;
        }
        if (worldAir) {
            return DiffKind.MISSING;
        }
        if (hologramState.equals(worldState)) {
            return DiffKind.MATCH;
        }
        if (baseBlockId(hologramState).equals(baseBlockId(worldState))) {
            return DiffKind.WRONG_STATE;
        }
        return DiffKind.WRONG_BLOCK;
    }

    public static boolean isAirState(String state) {
        if (state == null || state.isBlank()) {
            return true;
        }
        String base = baseBlockId(state);
        return "minecraft:air".equals(base)
                || "minecraft:cave_air".equals(base)
                || "minecraft:void_air".equals(base);
    }

    public static String baseBlockId(String state) {
        int bracket = state.indexOf('[');
        return bracket >= 0 ? state.substring(0, bracket) : state;
    }
}
