package io.github.oftx.aedix.core.scene;

import io.github.oftx.aedix.core.model.BlockCoord;

/**
 * Structured geometric operation expressed in selection-local coordinates (0 .. size-1).
 */
public sealed interface VoxelOp permits VoxelOp.FillBox, VoxelOp.HollowBox, VoxelOp.SetBlock, VoxelOp.ClearBox {

    record FillBox(BlockCoord from, BlockCoord to, String block) implements VoxelOp {
    }

    record HollowBox(BlockCoord from, BlockCoord to, String block) implements VoxelOp {
    }

    record SetBlock(BlockCoord pos, String block) implements VoxelOp {
    }

    record ClearBox(BlockCoord from, BlockCoord to) implements VoxelOp {
    }
}
