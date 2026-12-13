package io.github.oftx.aedix.core.eval;

import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.world.WorldReader;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic synthetic Minecraft worlds for evaluating Aedix perception and generation changes
 * headlessly (zero Minecraft runtime dependency).
 */
public final class SyntheticWorlds {

    private SyntheticWorlds() {
    }

    public record Scenario(
            String name,
            String description,
            FakeWorld world,
            RegionBox scanBox,
            BlockCoord origin,
            int manMadeColumns,
            int cliffColumns,
            int trueExposedSurfaceBlocks,
            int overhangHiddenColumns
    ) {}

    public static final class FakeWorld implements WorldReader {
        private final Map<BlockCoord, String> blocks = new HashMap<>();
        private final Map<BlockCoord, String> states = new HashMap<>();

        public void set(int x, int y, int z, String id) {
            BlockCoord c = new BlockCoord(x, y, z);
            if ("minecraft:air".equals(id)) {
                blocks.remove(c);
                states.remove(c);
            } else {
                blocks.put(c, id);
                states.remove(c);
            }
        }

        public void setState(int x, int y, int z, String id, String fullState) {
            BlockCoord c = new BlockCoord(x, y, z);
            blocks.put(c, id);
            states.put(c, fullState);
        }

        public void fill(int x1, int y1, int z1, int x2, int y2, int z2, String id) {
            int minX = Math.min(x1, x2), maxX = Math.max(x1, x2);
            int minY = Math.min(y1, y2), maxY = Math.max(y1, y2);
            int minZ = Math.min(z1, z2), maxZ = Math.max(z1, z2);
            for (int x = minX; x <= maxX; x++) {
                for (int y = minY; y <= maxY; y++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        set(x, y, z, id);
                    }
                }
            }
        }

        public int countExposedNonAirBlocks(RegionBox box) {
            int count = 0;
            for (int x = box.min().x(); x <= box.max().x(); x++) {
                for (int y = box.min().y(); y <= box.max().y(); y++) {
                    for (int z = box.min().z(); z <= box.max().z(); z++) {
                        String id = getBlockId(new BlockCoord(x, y, z));
                        if ("minecraft:air".equals(id)) {
                            continue;
                        }
                        if (isExposed(x, y, z)) {
                            count++;
                        }
                    }
                }
            }
            return count;
        }

        private boolean isExposed(int x, int y, int z) {
            return isTransparentOrAir(x + 1, y, z)
                    || isTransparentOrAir(x - 1, y, z)
                    || isTransparentOrAir(x, y + 1, z)
                    || isTransparentOrAir(x, y - 1, z)
                    || isTransparentOrAir(x, y, z + 1)
                    || isTransparentOrAir(x, y, z - 1);
        }

        private boolean isTransparentOrAir(int x, int y, int z) {
            String id = getBlockId(new BlockCoord(x, y, z));
            return "minecraft:air".equals(id)
                    || "minecraft:water".equals(id)
                    || id.endsWith("_glass")
                    || id.endsWith("_glass_pane")
                    || id.endsWith("_leaves")
                    || id.equals("minecraft:short_grass")
                    || id.equals("minecraft:poppy")
                    || id.equals("minecraft:torch");
        }

        @Override public boolean isWorldLoaded() { return true; }
        @Override public String currentDimensionId() { return "minecraft:overworld"; }
        @Override public int minBuildY() { return -64; }
        @Override public int maxBuildY() { return 319; }

        @Override
        public String getBlockId(BlockCoord coord) {
            return blocks.getOrDefault(coord, "minecraft:air");
        }

        @Override
        public String getBlockStateString(BlockCoord coord) {
            return states.getOrDefault(coord, getBlockId(coord));
        }
    }

    public static List<Scenario> allScenarios() {
        return List.of(
                flatMeadow(),
                steepSlope(),
                riverBank(),
                existingBuild(),
                retainingWall(),
                overhangCave()
        );
    }

    private static RegionBox standardBox() {
        // 32 x 24 x 32 = 24,576 blocks (within WorldBlockScanner 65,536 volume limit)
        return new RegionBox(new BlockCoord(0, 56, 0), new BlockCoord(31, 79, 31));
    }

    private static void plantOakTree(FakeWorld w, int cx, int groundY, int cz) {
        for (int dy = 1; dy <= 5; dy++) {
            w.setState(cx, groundY + dy, cz, "minecraft:oak_log", "minecraft:oak_log[axis=y]");
        }
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dy = 4; dy <= 6; dy++) {
                    if (Math.abs(dx) + Math.abs(dz) <= 3 && !(dx == 0 && dz == 0 && dy <= 5)) {
                        w.set(cx + dx, groundY + dy, cz + dz, "minecraft:oak_leaves");
                    }
                }
            }
        }
    }

    public static Scenario flatMeadow() {
        FakeWorld w = new FakeWorld();
        RegionBox box = standardBox();
        w.fill(0, 56, 0, 31, 60, 31, "minecraft:stone");
        w.fill(0, 61, 0, 31, 63, 31, "minecraft:dirt");
        w.fill(0, 64, 0, 31, 64, 31, "minecraft:grass_block");
        plantOakTree(w, 5, 64, 5);
        plantOakTree(w, 25, 64, 6);
        plantOakTree(w, 6, 64, 24);
        plantOakTree(w, 24, 64, 25);
        for (int x = 1; x < 31; x += 3) {
            for (int z = 1; z < 31; z += 4) {
                if ("minecraft:air".equals(w.getBlockId(new BlockCoord(x, 65, z)))) {
                    w.set(x, 65, z, (x + z) % 2 == 0 ? "minecraft:short_grass" : "minecraft:poppy");
                }
            }
        }
        return new Scenario(
                "flat_meadow",
                "Flat grass plain at Y=64 with 4 oak trees and scattered flora",
                w, box, new BlockCoord(16, 64, 16),
                0, 0, w.countExposedNonAirBlocks(box), 0
        );
    }

    public static Scenario steepSlope() {
        FakeWorld w = new FakeWorld();
        RegionBox box = standardBox();
        int[][] h = new int[32][32];
        for (int x = 0; x < 32; x++) {
            for (int z = 0; z < 32; z++) {
                int y = 62 + (x / 3);
                if (x >= 16) {
                    y += 3; // sharp 3-block cliff along x=16
                }
                h[x][z] = y;
                w.fill(x, 56, z, x, y - 3, z, "minecraft:stone");
                w.fill(x, y - 2, z, x, y - 1, z, "minecraft:dirt");
                w.set(x, y, z, x == 16 ? "minecraft:stone" : "minecraft:grass_block");
            }
        }
        int cliffCols = 0;
        for (int x = 0; x < 32; x++) {
            for (int z = 0; z < 32; z++) {
                boolean cliff = (x > 0 && Math.abs(h[x][z] - h[x - 1][z]) >= 2)
                        || (x < 31 && Math.abs(h[x][z] - h[x + 1][z]) >= 2)
                        || (z > 0 && Math.abs(h[x][z] - h[x][z - 1]) >= 2)
                        || (z < 31 && Math.abs(h[x][z] - h[x][z + 1]) >= 2);
                if (cliff) cliffCols++;
            }
        }
        return new Scenario(
                "steep_slope",
                "Rising slope (Y=62..75) with a 3-block cliff across X=16",
                w, box, new BlockCoord(16, 70, 16),
                0, cliffCols, w.countExposedNonAirBlocks(box), 0
        );
    }

    public static Scenario riverBank() {
        FakeWorld w = new FakeWorld();
        RegionBox box = standardBox();
        for (int x = 0; x < 32; x++) {
            double riverCenter = 15.5 + Math.sin(x * 0.25) * 3.0;
            for (int z = 0; z < 32; z++) {
                double dist = Math.abs(z - riverCenter);
                if (dist <= 3.0) {
                    int bedY = dist <= 1.5 ? 59 : 61;
                    w.fill(x, 56, z, x, bedY - 1, z, "minecraft:stone");
                    w.set(x, bedY, z, "minecraft:sand");
                    w.fill(x, bedY + 1, z, x, 63, z, "minecraft:water");
                } else {
                    int bankY = Math.min(67, 64 + (int) ((dist - 3.0) / 4.0));
                    w.fill(x, 56, z, x, bankY - 3, z, "minecraft:stone");
                    w.fill(x, bankY - 2, z, x, bankY - 1, z, "minecraft:dirt");
                    w.set(x, bankY, z, "minecraft:grass_block");
                }
            }
        }
        return new Scenario(
                "river_bank",
                "Winding river (water Y=63) flanked by sloping banks (Y=64..67)",
                w, box, new BlockCoord(16, 64, 16),
                0, 0, w.countExposedNonAirBlocks(box), 0
        );
    }

    public static Scenario existingBuild() {
        FakeWorld w = new FakeWorld();
        RegionBox box = standardBox();
        w.fill(0, 56, 0, 31, 60, 31, "minecraft:stone");
        w.fill(0, 61, 0, 31, 63, 31, "minecraft:dirt");
        w.fill(0, 64, 0, 31, 64, 31, "minecraft:grass_block");

        Set<Long> manMadeCols = new HashSet<>();
        // Player cottage at X=8..19, Z=8..17
        for (int x = 8; x <= 19; x++) {
            for (int z = 8; z <= 17; z++) {
                manMadeCols.add((((long) x) << 32) ^ z);
                w.set(x, 64, z, "minecraft:cobblestone");
                boolean wall = (x == 8 || x == 19 || z == 8 || z == 17);
                if (wall) {
                    w.set(x, 65, z, "minecraft:cobblestone");
                    for (int y = 66; y <= 68; y++) {
                        w.set(x, y, z, "minecraft:oak_planks");
                    }
                }
            }
        }
        // Front door & windows
        w.setState(13, 65, 17, "minecraft:oak_door", "minecraft:oak_door[facing=north,half=lower,hinge=left]");
        w.setState(13, 66, 17, "minecraft:oak_door", "minecraft:oak_door[facing=north,half=upper,hinge=left]");
        w.set(10, 66, 17, "minecraft:glass_pane");
        w.set(16, 66, 17, "minecraft:glass_pane");
        // Pitched spruce roof Y=69..73
        for (int layer = 0; layer <= 4; layer++) {
            int zMin = 8 + layer;
            int zMax = 17 - layer;
            for (int x = 7; x <= 20; x++) {
                manMadeCols.add((((long) x) << 32) ^ zMin);
                manMadeCols.add((((long) x) << 32) ^ zMax);
                w.setState(x, 69 + layer, zMin, "minecraft:spruce_stairs", "minecraft:spruce_stairs[facing=south]");
                w.setState(x, 69 + layer, zMax, "minecraft:spruce_stairs", "minecraft:spruce_stairs[facing=north]");
            }
        }
        // Garden wall at Z=22, X=5..24
        for (int x = 5; x <= 24; x++) {
            manMadeCols.add((((long) x) << 32) ^ 22);
            w.set(x, 65, 22, "minecraft:cobblestone_wall");
        }

        return new Scenario(
                "existing_build",
                "Flat meadow with an existing player cottage (X=7..20, Z=8..17) and garden wall",
                w, box, new BlockCoord(16, 64, 16),
                manMadeCols.size(), 0, w.countExposedNonAirBlocks(box), 0
        );
    }

    public static Scenario retainingWall() {
        FakeWorld w = new FakeWorld();
        RegionBox box = standardBox();
        w.fill(0, 56, 0, 31, 60, 31, "minecraft:stone");
        w.fill(0, 61, 0, 31, 64, 31, "minecraft:dirt");
        w.fill(0, 65, 0, 31, 65, 31, "minecraft:grass_block");

        // Irregular stepped dirt hill/wall on the West side (X=0..12, Z=3..28) up to Y=70
        for (int z = 3; z <= 28; z++) {
            int edgeX = 9 + (int) Math.round(Math.sin(z * 0.45) * 3.0);
            for (int x = 0; x <= edgeX; x++) {
                int topY = (x <= edgeX - 2) ? 70 : 68;
                w.fill(x, 65, z, x, topY - 1, z, "minecraft:dirt");
                w.set(x, topY, z, "minecraft:grass_block");
            }
        }
        // Courtyard floor on East side (X=14..28, Z=4..27) at Y=65
        w.fill(14, 65, 4, 28, 65, 27, "minecraft:polished_andesite");

        return new Scenario(
                "retaining_wall",
                "Irregular stepped dirt retaining wall (West) adjacent to a polished_andesite courtyard",
                w, box, new BlockCoord(14, 65, 16),
                15 * 24, 26, w.countExposedNonAirBlocks(box), 0
        );
    }

    public static Scenario overhangCave() {
        FakeWorld w = new FakeWorld();
        RegionBox box = standardBox();
        // Base floor at Y=64
        w.fill(0, 56, 0, 31, 63, 31, "minecraft:stone");
        w.fill(0, 64, 0, 31, 64, 31, "minecraft:grass_block");

        // Mountain back wall & overhanging stone/grass roof at Y=71..75 covering X=6..24, Z=6..24
        w.fill(6, 65, 6, 24, 70, 8, "minecraft:stone");
        w.fill(6, 71, 6, 24, 74, 24, "minecraft:stone");
        w.fill(6, 75, 6, 24, 75, 24, "minecraft:grass_block");

        // Interior cave chamber under overhang (X=8..22, Y=65..70, Z=9..22) with pillars and torches
        w.fill(10, 65, 14, 10, 70, 14, "minecraft:oak_fence");
        w.fill(20, 65, 14, 20, 70, 14, "minecraft:oak_fence");
        w.set(15, 66, 9, "minecraft:torch");
        w.set(15, 65, 16, "minecraft:chest");

        int hiddenCols = (24 - 6 + 1) * (24 - 9 + 1); // 19 x 16 = 304 columns with open space beneath overhang
        return new Scenario(
                "overhang_cave",
                "Stone/grass overhang (Y=71..75) hiding a 6-block tall cave chamber (Y=65..70) underneath",
                w, box, new BlockCoord(15, 65, 16),
                4, 0, w.countExposedNonAirBlocks(box), hiddenCols
        );
    }
}
