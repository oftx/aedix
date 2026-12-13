package io.github.oftx.aedix.core.terrain;

import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.world.WorldReader;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerrainSamplerTest {

    @Test
    void filtersVegetationDetectsWaterAndComputesSlopeAndMaterialStats() {
        FakeWorldReader world = new FakeWorldReader();
        // Column (0,0): grass_block at y=64, short_grass at 65, oak_leaves at 67
        world.set(0, 64, 0, "minecraft:grass_block");
        world.set(0, 65, 0, "minecraft:short_grass");
        world.set(0, 67, 0, "minecraft:oak_leaves");

        // Column (1,0): stone at y=66 (slope +2)
        world.set(1, 66, 0, "minecraft:stone");

        // Column (0,1): water from y=62..63 over sand at 61
        world.set(0, 61, 1, "minecraft:sand");
        world.set(0, 62, 1, "minecraft:water");
        world.set(0, 63, 1, "minecraft:water");

        // Column (1,1): pure air (void column)

        RegionBox region = RegionBox.fromCorners(new BlockCoord(0, 60, 0), new BlockCoord(1, 70, 1));
        TerrainSnapshot snap = TerrainSampler.sample(world, region);

        assertEquals(64, snap.groundY(0, 0));
        assertFalse(snap.isWater(0, 0));

        assertEquals(66, snap.groundY(1, 0));
        assertFalse(snap.isWater(1, 0));

        assertEquals(63, snap.groundY(0, 1));
        assertTrue(snap.isWater(0, 1));

        assertEquals(TerrainSnapshot.NO_GROUND, snap.groundY(1, 1));
        assertFalse(snap.isWater(1, 1));

        assertEquals(63, snap.minGroundY());
        assertEquals(66, snap.maxGroundY());
        assertEquals(3, snap.slopeSpan());
        assertEquals(3, snap.groundColumns());
        assertEquals(1, snap.waterColumns());
        assertEquals(2, snap.vegetationFilteredCount());
        assertEquals(1, snap.surfaceBlockCounts().get("minecraft:grass_block"));
        assertEquals(1, snap.surfaceBlockCounts().get("minecraft:stone"));
        assertEquals(1, snap.surfaceBlockCounts().get("minecraft:water"));
    }

    private static final class FakeWorldReader implements WorldReader {
        private final Map<BlockCoord, String> blocks = new HashMap<>();

        void set(int x, int y, int z, String id) {
            blocks.put(new BlockCoord(x, y, z), id);
        }

        @Override
        public boolean isWorldLoaded() {
            return true;
        }

        @Override
        public String currentDimensionId() {
            return "minecraft:overworld";
        }

        @Override
        public int minBuildY() {
            return -64;
        }

        @Override
        public int maxBuildY() {
            return 319;
        }

        @Override
        public String getBlockId(BlockCoord coord) {
            return blocks.getOrDefault(coord, "minecraft:air");
        }

        @Override
        public String getBlockStateString(BlockCoord coord) {
            return getBlockId(coord);
        }
    }
}
