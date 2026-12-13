package io.github.oftx.aedix.world;

import io.github.oftx.aedix.core.build.FillVolumeCoalescer.BuildVolume;
import io.github.oftx.aedix.core.model.BlockCoord;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Execution SPI for applying planned builds back into the Minecraft world.
 * Pure-client mode uses rate-limited command queues; future server mode can plug in direct ServerLevel writes.
 */
public interface WorldBuilder {

    record BlockPlacement(BlockCoord worldPos, String blockState) {
        public BlockPlacement {
            Objects.requireNonNull(worldPos, "worldPos");
            Objects.requireNonNull(blockState, "blockState");
        }
    }

    enum JobState {
        IDLE,
        RUNNING,
        COMPLETED,
        CANCELLED,
        FAILED
    }

    record BuildJobStatus(
            String jobId,
            JobState state,
            int totalBlocks,
            int completedBlocks,
            int failedBlocks,
            String message
    ) {
        public static BuildJobStatus idle() {
            return new BuildJobStatus("", JobState.IDLE, 0, 0, 0, "No build job active");
        }
    }

    String backendId();

    boolean isAvailable();

    BuildJobStatus submitBuild(List<BlockPlacement> placements, int blocksPerTick);

    /**
     * Submits pre-coalesced 3D fill/setblock volumes directly (used by optimized octree rollback).
     * Default implementation expands volumes back into individual placements for simple test backends.
     */
    default BuildJobStatus submitVolumes(List<BuildVolume> volumes, int logicalBlockCount, int commandsPerTick) {
        if (volumes == null || volumes.isEmpty()) {
            return submitBuild(List.of(), commandsPerTick);
        }
        List<BlockPlacement> expanded = new ArrayList<>(Math.max(logicalBlockCount, volumes.size()));
        for (BuildVolume v : volumes) {
            for (int y = v.min().y(); y <= v.max().y(); y++) {
                for (int z = v.min().z(); z <= v.max().z(); z++) {
                    for (int x = v.min().x(); x <= v.max().x(); x++) {
                        expanded.add(new BlockPlacement(new BlockCoord(x, y, z), v.blockState()));
                    }
                }
            }
        }
        return submitBuild(expanded, commandsPerTick);
    }

    BuildJobStatus cancelBuild();

    BuildJobStatus status();

    default void setSpeed(int commandsPerTick, int tickInterval) {
    }

    default int commandsPerTick() {
        return 4;
    }

    default int tickInterval() {
        return 1;
    }
}
