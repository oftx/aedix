package io.github.oftx.aedix.core.terrain;

import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.world.WorldReader;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Pure-Java terrain sampler that scans a {@link RegionBox} or individual world columns through {@link WorldReader},
 * filtering surface vegetation and recording ground elevation, water columns, surface material,
 * and beneath-surface overhang cavities.
 */
public final class TerrainSampler {

    private static final int OVERHANG_PROBE_DEPTH = 32;

    public record ColumnSample(
            int groundY,
            boolean water,
            String surfaceBlock,
            int vegetationFiltered,
            boolean hasOverhangSpace
    ) {
        public ColumnSample(int groundY, boolean water, String surfaceBlock, int vegetationFiltered) {
            this(groundY, water, surfaceBlock, vegetationFiltered, false);
        }
    }

    private TerrainSampler() {
    }

    /**
     * Scans a single world (wx, wz) column top-down between scanTop and scanBottom, skipping air and surface vegetation.
     * Also probes up to {@value #OVERHANG_PROBE_DEPTH} blocks below the first solid surface to detect 2-high air cavities
     * (overhangs, caves, or elevated roofs).
     */
    public static ColumnSample sampleColumn(WorldReader reader, int wx, int wz, int scanTop, int scanBottom) {
        int top = Math.min(scanTop, reader.maxBuildY());
        int bottom = Math.max(scanBottom, reader.minBuildY());
        int foundY = TerrainSnapshot.NO_GROUND;
        boolean sawFluid = false;
        boolean sawLava = false;
        boolean sawAirAbove = false;
        int vegetationFiltered = 0;
        String surfaceBlock = null;
        boolean hasOverhangSpace = false;

        for (int wy = top; wy >= bottom; wy--) {
            String blockId = reader.getBlockId(new BlockCoord(wx, wy, wz));
            if (BlockClassifier.isAir(blockId)) {
                sawAirAbove = true;
                continue;
            }
            if (BlockClassifier.isFluid(blockId)) {
                sawFluid = true;
                if (BlockClassifier.isLava(blockId)) {
                    sawLava = true;
                }
                if (foundY == TerrainSnapshot.NO_GROUND) {
                    foundY = wy;
                }
                continue;
            }
            if (BlockClassifier.isVegetationOrClutter(blockId)) {
                vegetationFiltered++;
                continue;
            }
            if (!sawFluid) {
                if (!sawAirAbove && wy == top) {
                    // Scan box starts inside solid ceiling rock (enclosed cave or Nether roof):
                    // descend through ceiling rock to see if there is an interior cavern floor below.
                    int consecutiveAir = 0;
                    boolean sawCavity = false;
                    int interiorFloorY = TerrainSnapshot.NO_GROUND;
                    String interiorSurface = null;
                    boolean interiorFluid = false;
                    boolean interiorLava = false;
                    int probeFloor = Math.max(bottom, top - OVERHANG_PROBE_DEPTH);
                    for (int py = wy - 1; py >= probeFloor; py--) {
                        String below = reader.getBlockId(new BlockCoord(wx, py, wz));
                        if (BlockClassifier.isAir(below)) {
                            consecutiveAir++;
                            if (consecutiveAir >= 2) {
                                sawCavity = true;
                            }
                        } else if (BlockClassifier.isFluid(below)) {
                            if (sawCavity) {
                                interiorFluid = true;
                                interiorLava = BlockClassifier.isLava(below);
                                interiorFloorY = py;
                                interiorSurface = interiorLava ? "minecraft:lava" : "minecraft:water";
                                break;
                            }
                            consecutiveAir = 0;
                        } else if (BlockClassifier.isVegetationOrClutter(below)) {
                            if (sawCavity) {
                                vegetationFiltered++;
                            }
                        } else {
                            if (sawCavity) {
                                interiorFloorY = py;
                                interiorSurface = below;
                                break;
                            }
                            consecutiveAir = 0;
                        }
                    }
                    if (interiorFloorY != TerrainSnapshot.NO_GROUND) {
                        foundY = interiorFloorY;
                        surfaceBlock = interiorSurface;
                        sawFluid = interiorFluid;
                        sawLava = interiorLava;
                        hasOverhangSpace = true;
                        break;
                    }
                }
                foundY = wy;
                surfaceBlock = blockId;
                // Probe below the first solid roof/surface for a >=2-block tall air cavity
                // bounded by a solid floor underneath (prevents false positives at void/box bottom)
                int probeFloor = Math.max(bottom, wy - OVERHANG_PROBE_DEPTH);
                int consecutiveAir = 0;
                boolean sawCavity = false;
                for (int py = wy - 1; py >= probeFloor; py--) {
                    String below = reader.getBlockId(new BlockCoord(wx, py, wz));
                    if (BlockClassifier.isAir(below)) {
                        consecutiveAir++;
                        if (consecutiveAir >= 2) {
                            sawCavity = true;
                        }
                    } else {
                        if (sawCavity) {
                            hasOverhangSpace = true;
                            break;
                        }
                        consecutiveAir = 0;
                    }
                }
            } else {
                surfaceBlock = sawLava ? "minecraft:lava" : "minecraft:water";
            }
            break;
        }
        if (sawFluid && surfaceBlock == null) {
            surfaceBlock = sawLava ? "minecraft:lava" : "minecraft:water";
        }
        return new ColumnSample(foundY, sawFluid, surfaceBlock, vegetationFiltered, hasOverhangSpace);
    }

    public static TerrainSnapshot sample(WorldReader reader, RegionBox region) {
        Objects.requireNonNull(reader, "reader");
        Objects.requireNonNull(region, "region");
        if (!reader.isWorldLoaded()) {
            throw new IllegalStateException("No Minecraft world is currently loaded");
        }

        int sizeX = region.sizeX();
        int sizeZ = region.sizeZ();
        int[][] heightMap = new int[sizeX][sizeZ];
        boolean[][] waterMask = new boolean[sizeX][sizeZ];
        String[][] surfaceBlocks = new String[sizeX][sizeZ];
        boolean[][] overhangMask = new boolean[sizeX][sizeZ];

        int scanTop = Math.min(region.max().y(), reader.maxBuildY());
        int scanBottom = Math.max(region.min().y(), reader.minBuildY());

        int minGroundY = Integer.MAX_VALUE;
        int maxGroundY = Integer.MIN_VALUE;
        int groundColumns = 0;
        int waterColumns = 0;
        int vegetationFiltered = 0;
        Map<String, Integer> rawCounts = new HashMap<>();

        for (int lx = 0; lx < sizeX; lx++) {
            int wx = region.min().x() + lx;
            for (int lz = 0; lz < sizeZ; lz++) {
                int wz = region.min().z() + lz;
                ColumnSample col = sampleColumn(reader, wx, wz, scanTop, scanBottom);
                vegetationFiltered += col.vegetationFiltered();
                if (col.surfaceBlock() != null) {
                    rawCounts.merge(col.surfaceBlock(), 1, Integer::sum);
                }

                heightMap[lx][lz] = col.groundY();
                waterMask[lx][lz] = col.water();
                surfaceBlocks[lx][lz] = col.surfaceBlock();
                overhangMask[lx][lz] = col.hasOverhangSpace();

                if (col.water()) {
                    waterColumns++;
                }
                if (col.groundY() != TerrainSnapshot.NO_GROUND) {
                    groundColumns++;
                    minGroundY = Math.min(minGroundY, col.groundY());
                    maxGroundY = Math.max(maxGroundY, col.groundY());
                }
            }
        }

        if (groundColumns == 0) {
            minGroundY = TerrainSnapshot.NO_GROUND;
            maxGroundY = TerrainSnapshot.NO_GROUND;
        }

        Map<String, Integer> sortedCounts = new LinkedHashMap<>();
        rawCounts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .forEach(entry -> sortedCounts.put(entry.getKey(), entry.getValue()));

        return new TerrainSnapshot(
                region,
                reader.currentDimensionId(),
                heightMap,
                waterMask,
                surfaceBlocks,
                overhangMask,
                minGroundY,
                maxGroundY,
                groundColumns,
                waterColumns,
                vegetationFiltered,
                sortedCounts
        );
    }
}
