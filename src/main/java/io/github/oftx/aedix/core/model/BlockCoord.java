package io.github.oftx.aedix.core.model;

/**
 * Immutable 3D integer block coordinate independent of Minecraft runtime classes.
 */
public record BlockCoord(int x, int y, int z) {

    public BlockCoord offset(int dx, int dy, int dz) {
        return new BlockCoord(x + dx, y + dy, z + dz);
    }

    public BlockCoord subtract(BlockCoord origin) {
        return new BlockCoord(x - origin.x, y - origin.y, z - origin.z);
    }
}
