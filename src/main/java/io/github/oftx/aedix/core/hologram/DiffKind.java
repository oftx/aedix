package io.github.oftx.aedix.core.hologram;

/**
 * Visual difference classification between a projected hologram voxel and the real Minecraft world block.
 */
public enum DiffKind {
    MATCH,
    MISSING,
    WRONG_BLOCK,
    WRONG_STATE,
    EXTRA
}
