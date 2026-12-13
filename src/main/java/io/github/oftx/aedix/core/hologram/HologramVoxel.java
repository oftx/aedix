package io.github.oftx.aedix.core.hologram;

import io.github.oftx.aedix.core.model.BlockCoord;

import java.util.Objects;

/**
 * Single projected voxel positioned in world coordinates.
 *
 * @param worldPos      world-space block coordinate
 * @param blockState    namespaced block state string (e.g. {@code minecraft:oak_stairs[facing=north]})
 * @param stagedPreview true if this voxel comes from an uncommitted {@code preview_voxel_ops} candidate
 */
public record HologramVoxel(
        BlockCoord worldPos,
        String blockState,
        boolean stagedPreview
) {
    public HologramVoxel {
        Objects.requireNonNull(worldPos, "worldPos");
        Objects.requireNonNull(blockState, "blockState");
    }
}
