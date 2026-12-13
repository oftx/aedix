package io.github.oftx.aedix.core.build;

import io.github.oftx.aedix.core.build.FillVolumeCoalescer.BuildVolume;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.world.WorldBuilder.BlockPlacement;
import io.github.oftx.aedix.world.WorldReader;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RollbackPlannerAndMatchingTest {

    private static final class MockWorld implements WorldReader {
        final Map<BlockCoord, String> blocks = new HashMap<>();
        final Set<Long> unloadedChunks = new HashSet<>();

        void markChunkUnloaded(int cx, int cz) {
            unloadedChunks.add((((long) cx) << 32) ^ (cz & 0xffffffffL));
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
        public boolean isChunkLoaded(BlockCoord coord) {
            long key = (((long) (coord.x() >> 4)) << 32) ^ ((coord.z() >> 4) & 0xffffffffL);
            return !unloadedChunks.contains(key);
        }

        @Override
        public String getBlockId(BlockCoord coord) {
            return BlockStateMatcher.blockId(getBlockStateString(coord));
        }

        @Override
        public String getBlockStateString(BlockCoord coord) {
            if (!isChunkLoaded(coord)) {
                return "minecraft:void_air";
            }
            return blocks.getOrDefault(coord, "minecraft:air");
        }

        void applyVolumes(List<BuildVolume> volumes) {
            for (BuildVolume v : volumes) {
                for (int y = v.min().y(); y <= v.max().y(); y++) {
                    for (int z = v.min().z(); z <= v.max().z(); z++) {
                        for (int x = v.min().x(); x <= v.max().x(); x++) {
                            blocks.put(new BlockCoord(x, y, z), v.blockState());
                        }
                    }
                }
            }
        }
    }

    @Test
    void blockStateMatcherSkipsEquivalentStatesAndUnloadedChunks() {
        assertTrue(BlockStateMatcher.matchesNormalized(
                "minecraft:spruce_leaves[distance=3,persistent=true]",
                "minecraft:spruce_leaves[persistent=true]"));
        assertFalse(BlockStateMatcher.matchesNormalized(
                "minecraft:spruce_leaves[distance=3,persistent=false]",
                "minecraft:spruce_leaves[persistent=true]"));
        assertTrue(BlockStateMatcher.matchesNormalized(
                "minecraft:oak_stairs[half=bottom,facing=north]",
                "minecraft:oak_stairs[facing=north,half=bottom]"));
        assertTrue(BlockStateMatcher.matchesNormalized("minecraft:cave_air", "minecraft:air"));
        assertFalse(BlockStateMatcher.matchesNormalized("minecraft:void_air", "minecraft:air"));

        MockWorld world = new MockWorld();
        world.blocks.put(new BlockCoord(0, 64, 0), "minecraft:spruce_leaves[distance=4,persistent=true]");
        world.blocks.put(new BlockCoord(1, 64, 0), "minecraft:dirt");
        world.markChunkUnloaded(10, 10);

        Map<BlockCoord, String> local = Map.of(
                new BlockCoord(0, 0, 0), "minecraft:spruce_leaves[persistent=true]",
                new BlockCoord(1, 0, 0), "minecraft:stone",
                new BlockCoord(160, 0, 160), "minecraft:stone"
        );

        BuildPlanner.BuildPlan plan = BuildPlanner.plan(null, new BlockCoord(0, 64, 0), local, world);
        assertEquals(1, plan.placements().size(), "Only dirt->stone should be queued");
        assertEquals(1, plan.skippedMatching(), "Equivalent spruce_leaves should be skipped");
        assertEquals(1, plan.skippedUnloaded(), "Unloaded chunk block should be skipped");
    }

    @Test
    void octreeAirWipeCompressesLacyCanopyAndProtectsExistingTerrainLosslessly() {
        MockWorld world = new MockWorld();
        List<BlockPlacement> originalSnapshot = new ArrayList<>();

        // 1. Place a protected existing stone pillar inside the lower section (must NEVER be touched!)
        Set<BlockCoord> protectedStone = new HashSet<>();
        for (int y = 64; y < 72; y++) {
            BlockCoord p = new BlockCoord(5, y, 5);
            world.blocks.put(p, "minecraft:stone_bricks");
            protectedStone.add(p);
        }

        // 2. Simulate a 3D checkerboard lacy canopy of 512 leaves in the sky (Y=80..95, X=0..15, Z=0..15)
        //    Naive coalescing would need 512 separate /setblock commands!
        for (int x = 0; x < 16; x++) {
            for (int y = 80; y < 96; y++) {
                for (int z = 0; z < 16; z++) {
                    if (((x + y + z) & 1) == 0 && (x < 8)) {
                        BlockCoord c = new BlockCoord(x, y, z);
                        world.blocks.put(c, "minecraft:spruce_leaves[persistent=true]");
                        originalSnapshot.add(new BlockPlacement(c, "minecraft:air"));
                    }
                }
            }
        }

        // 3. Simulate lower roots replacing some grass & air around the protected stone pillar
        for (int x = 0; x < 10; x++) {
            for (int z = 0; z < 10; z++) {
                BlockCoord c = new BlockCoord(x, 65, z);
                if (protectedStone.contains(c)) {
                    continue;
                }
                world.blocks.put(c, "minecraft:spruce_wood");
                originalSnapshot.add(new BlockPlacement(c, (x < 3) ? "minecraft:grass_block" : "minecraft:air"));
            }
        }

        // 4. Add 50 blocks that were NEVER placed (simulating partial build / disconnect) -> should be skipped!
        for (int x = 20; x < 70; x++) {
            originalSnapshot.add(new BlockPlacement(new BlockCoord(x, 90, 0), "minecraft:air"));
        }

        RollbackPlanner.RollbackPlan rbPlan = RollbackPlanner.plan(originalSnapshot, world, 4_096);

        assertEquals(50, rbPlan.skippedMatching(), "Unchanged blocks from partial build must be skipped");
        assertTrue(rbPlan.volumes().size() < 40,
                "Expected dramatic octree compression over >1000 lacy blocks, got " + rbPlan.volumes().size() + " commands");

        // Verify top-down air wipe precedes bottom-up non-air restoration
        assertTrue(rbPlan.airWipeVolumes() > 0);
        assertTrue(rbPlan.nonAirVolumes() > 0);
        assertEquals("minecraft:air", rbPlan.volumes().get(0).blockState());
        assertEquals("minecraft:grass_block", rbPlan.volumes().get(rbPlan.volumes().size() - 1).blockState());

        // Apply rollback volumes and verify 100% lossless restoration + ZERO damage to protected blocks
        world.applyVolumes(rbPlan.volumes());
        for (BlockCoord p : protectedStone) {
            assertEquals("minecraft:stone_bricks", world.getBlockStateString(p),
                    "Protected block at " + p + " must never be overwritten by air-wipe!");
        }
        for (BlockPlacement orig : originalSnapshot) {
            assertTrue(world.matchesBlockState(orig.worldPos(), orig.blockState()),
                    "Coordinate " + orig.worldPos() + " was not restored to " + orig.blockState());
        }
    }
}
