package io.github.oftx.aedix.core.build;

import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixException.ErrorCode;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.core.selection.SelectionState;
import io.github.oftx.aedix.world.WorldBuilder.BlockPlacement;
import io.github.oftx.aedix.world.WorldReader;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Plans bottom-up world block placements and captures pre-build rollback snapshots,
 * skipping blocks that already semantically match the live world or lie in unloaded chunks.
 */
public final class BuildPlanner {

    private static final Comparator<BlockPlacement> BOTTOM_UP = Comparator
            .comparingInt((BlockPlacement p) -> p.worldPos().y())
            .thenComparingInt(p -> p.worldPos().z())
            .thenComparingInt(p -> p.worldPos().x());

    private BuildPlanner() {
    }

    public record BuildPlan(
            List<BlockPlacement> placements,
            List<BlockPlacement> originalBlocks,
            int skippedMatching,
            int skippedUnloaded
    ) {
        public BuildPlan(
                List<BlockPlacement> placements,
                List<BlockPlacement> originalBlocks,
                int skippedMatching
        ) {
            this(placements, originalBlocks, skippedMatching, 0);
        }
    }

    public static BuildPlan plan(
            SelectionState selection,
            Map<BlockCoord, String> localBlocks,
            WorldReader reader
    ) {
        RegionBox region = selection.region()
                .orElseThrow(() -> new AedixException(ErrorCode.NO_SELECTION, "No complete selection is active"));
        return plan(selection, region.min(), localBlocks, reader);
    }

    public static BuildPlan plan(
            SelectionState selection,
            BlockCoord origin,
            Map<BlockCoord, String> localBlocks,
            WorldReader reader
    ) {
        if (origin == null) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "World origin is required to build");
        }
        if (localBlocks == null || localBlocks.isEmpty()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "VoxelScene has no committed blocks to build");
        }

        List<BlockPlacement> placements = new ArrayList<>();
        List<BlockPlacement> originals = new ArrayList<>();
        int skippedMatching = 0;
        int skippedUnloaded = 0;

        int ox = origin.x();
        int oy = origin.y();
        int oz = origin.z();
        boolean enforceLock = selection != null && selection.writeLock().isPresent();

        for (Map.Entry<BlockCoord, String> entry : localBlocks.entrySet()) {
            BlockCoord local = entry.getKey();
            BlockCoord world = new BlockCoord(ox + local.x(), oy + local.y(), oz + local.z());
            if (enforceLock && !selection.isWritable(world)) {
                throw new AedixException(ErrorCode.WRITE_LOCKED,
                        "World coordinate " + world + " is outside the active write-lock region");
            }

            if (!reader.isChunkLoaded(world)) {
                skippedUnloaded++;
                continue;
            }

            String targetState = entry.getValue();
            if (reader.matchesBlockState(world, targetState)) {
                skippedMatching++;
                continue;
            }

            String currentWorldState = reader.getBlockStateString(world);
            placements.add(new BlockPlacement(world, targetState));
            originals.add(new BlockPlacement(world, currentWorldState));
        }

        placements.sort(BOTTOM_UP);
        originals.sort(BOTTOM_UP);
        return new BuildPlan(List.copyOf(placements), List.copyOf(originals), skippedMatching, skippedUnloaded);
    }
}
