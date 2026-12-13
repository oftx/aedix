package io.github.oftx.aedix.world;

import io.github.oftx.aedix.core.model.BlockCoord;

import java.util.Optional;

/**
 * Read-only SPI for querying Minecraft world state and optional player spatial context.
 * Implemented by ClientLevel in pure-client mode and optionally ServerLevel in future server mode.
 */
public interface WorldReader {

    boolean isWorldLoaded();

    String currentDimensionId();

    int minBuildY();

    int maxBuildY();

    /**
     * Returns the namespaced block ID (e.g. {@code minecraft:stone}), without state properties.
     */
    String getBlockId(BlockCoord coord);

    /**
     * Returns the full serialized block state string (e.g. {@code minecraft:oak_stairs[facing=north]}).
     */
    String getBlockStateString(BlockCoord coord);

    /**
     * Returns true if the chunk containing {@code coord} is currently loaded in the world.
     * Headless/test implementations default to {@code true}.
     */
    default boolean isChunkLoaded(BlockCoord coord) {
        return true;
    }

    /**
     * Semantically compares the live world block at {@code coord} against {@code targetState},
     * accounting for omitted default properties (e.g. {@code minecraft:spruce_wood} matching
     * {@code minecraft:spruce_wood[axis=y]}) and auto-computed neighbor states.
     */
    default boolean matchesBlockState(BlockCoord coord, String targetState) {
        return io.github.oftx.aedix.core.build.BlockStateMatcher.matchesNormalized(getBlockStateString(coord), targetState);
    }

    /**
     * Returns the player's current block position (feet) if available.
     */
    default Optional<BlockCoord> playerPosition() {
        return Optional.empty();
    }

    /**
     * Returns the player's horizontal facing direction ("north", "south", "east", "west").
     */
    default String playerFacing() {
        return "south";
    }

    /**
     * Raycasts from the player's eye position up to {@code maxDistance} blocks to find the targeted block.
     */
    default Optional<BlockCoord> targetBlock(double maxDistance) {
        return Optional.empty();
    }

    /**
     * Returns true if {@code blockId} (namespaced, without state properties) exists in the live Minecraft
     * block registry. Headless/test implementations default to {@code true}.
     */
    default boolean isKnownBlockId(String blockId) {
        return true;
    }
}
