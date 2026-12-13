package io.github.oftx.aedix.core.terrain;

import io.github.oftx.aedix.core.model.RegionBox;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Compact terrain elevation, water mask, surface material, and overhang summary for a selected site.
 */
public final class TerrainSnapshot {

    public static final int NO_GROUND = Integer.MIN_VALUE;

    private final RegionBox region;
    private final String dimensionId;
    private final int[][] heightMap;
    private final boolean[][] waterMask;
    private final String[][] surfaceBlocks;
    private final boolean[][] overhangMask;
    private final int minGroundY;
    private final int maxGroundY;
    private final int groundColumns;
    private final int waterColumns;
    private final int vegetationFilteredCount;
    private final Map<String, Integer> surfaceBlockCounts;

    public TerrainSnapshot(
            RegionBox region,
            String dimensionId,
            int[][] heightMap,
            boolean[][] waterMask,
            int minGroundY,
            int maxGroundY,
            int groundColumns,
            int waterColumns,
            int vegetationFilteredCount,
            Map<String, Integer> surfaceBlockCounts
    ) {
        this(region, dimensionId, heightMap, waterMask, null, null,
                minGroundY, maxGroundY, groundColumns, waterColumns, vegetationFilteredCount, surfaceBlockCounts);
    }

    public TerrainSnapshot(
            RegionBox region,
            String dimensionId,
            int[][] heightMap,
            boolean[][] waterMask,
            String[][] surfaceBlocks,
            boolean[][] overhangMask,
            int minGroundY,
            int maxGroundY,
            int groundColumns,
            int waterColumns,
            int vegetationFilteredCount,
            Map<String, Integer> surfaceBlockCounts
    ) {
        this.region = region;
        this.dimensionId = dimensionId;
        this.heightMap = heightMap;
        this.waterMask = waterMask;
        this.surfaceBlocks = surfaceBlocks;
        this.overhangMask = overhangMask;
        this.minGroundY = minGroundY;
        this.maxGroundY = maxGroundY;
        this.groundColumns = groundColumns;
        this.waterColumns = waterColumns;
        this.vegetationFilteredCount = vegetationFilteredCount;
        this.surfaceBlockCounts = Collections.unmodifiableMap(new LinkedHashMap<>(surfaceBlockCounts));
    }

    public RegionBox region() {
        return region;
    }

    public String dimensionId() {
        return dimensionId;
    }

    public int groundY(int localX, int localZ) {
        return heightMap[localX][localZ];
    }

    public boolean isWater(int localX, int localZ) {
        return waterMask[localX][localZ];
    }

    public String surfaceBlock(int localX, int localZ) {
        return surfaceBlocks == null ? null : surfaceBlocks[localX][localZ];
    }

    public boolean hasOverhangSpace(int localX, int localZ) {
        return overhangMask != null && overhangMask[localX][localZ];
    }

    public int minGroundY() {
        return minGroundY;
    }

    public int maxGroundY() {
        return maxGroundY;
    }

    public int slopeSpan() {
        return groundColumns == 0 ? 0 : maxGroundY - minGroundY;
    }

    public int groundColumns() {
        return groundColumns;
    }

    public int waterColumns() {
        return waterColumns;
    }

    public int vegetationFilteredCount() {
        return vegetationFilteredCount;
    }

    public Map<String, Integer> surfaceBlockCounts() {
        return surfaceBlockCounts;
    }
}
