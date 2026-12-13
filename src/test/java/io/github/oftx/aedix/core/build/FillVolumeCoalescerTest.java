package io.github.oftx.aedix.core.build;

import io.github.oftx.aedix.core.build.FillVolumeCoalescer.BuildVolume;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.world.WorldBuilder.BlockPlacement;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FillVolumeCoalescerTest {

    @Test
    void merges3DCuboidAndSingletonsLosslessly() {
        List<BlockPlacement> placements = new ArrayList<>();
        // 4x3x2 solid stone cuboid (24 blocks) -> should coalesce into 1 fill command
        for (int x = 10; x < 14; x++) {
            for (int y = 64; y < 67; y++) {
                for (int z = 20; z < 22; z++) {
                    placements.add(new BlockPlacement(new BlockCoord(x, y, z), "minecraft:stone"));
                }
            }
        }
        // 1 isolated lantern -> 1 setblock command
        placements.add(new BlockPlacement(new BlockCoord(15, 68, 25), "minecraft:lantern[hanging=true]"));

        List<BuildVolume> volumes = FillVolumeCoalescer.coalesce(placements);
        assertEquals(2, volumes.size());

        BuildVolume first = volumes.get(0);
        assertFalse(first.isSingleBlock());
        assertEquals(24, first.blockCount());
        assertEquals("fill 10 64 20 13 66 21 minecraft:stone strict", first.toVanillaCommand());
        assertEquals("fill 10 64 20 13 66 21 minecraft:stone", first.toVanillaCommand(false));

        BuildVolume second = volumes.get(1);
        assertTrue(second.isSingleBlock());
        assertEquals(1, second.blockCount());
        assertEquals("setblock 15 68 25 minecraft:lantern[hanging=true] strict", second.toVanillaCommand());
        assertEquals("setblock 15 68 25 minecraft:lantern[hanging=true]", second.toVanillaCommand(false));
    }

    @Test
    void splitsOversizedVolumesAndReconstructsExactBlockMap() {
        List<BlockPlacement> placements = new ArrayList<>();
        Map<BlockCoord, String> expected = new HashMap<>();
        // 5x6x4 = 120 blocks, split with maxBoxVolume = 40 -> 3 slices of height 2 (5*4*2 = 40)
        for (int x = 0; x < 5; x++) {
            for (int y = 0; y < 6; y++) {
                for (int z = 0; z < 4; z++) {
                    BlockCoord c = new BlockCoord(x, y, z);
                    String state = (x == 2 && y == 3 && z == 1) ? "minecraft:gold_block" : "minecraft:white_concrete";
                    placements.add(new BlockPlacement(c, state));
                    expected.put(c, state);
                }
            }
        }

        List<BuildVolume> volumes = FillVolumeCoalescer.coalesce(placements, 40);
        assertTrue(volumes.size() < 20, "Expected heavy command reduction, got " + volumes.size());

        Map<BlockCoord, String> reconstructed = new HashMap<>();
        for (BuildVolume v : volumes) {
            assertTrue(v.blockCount() <= 40, "Volume exceeded cap: " + v.blockCount());
            for (int x = v.min().x(); x <= v.max().x(); x++) {
                for (int y = v.min().y(); y <= v.max().y(); y++) {
                    for (int z = v.min().z(); z <= v.max().z(); z++) {
                        BlockCoord c = new BlockCoord(x, y, z);
                        assertNull(reconstructed.put(c, v.blockState()), "Overlapping volume at " + c);
                    }
                }
            }
        }
        assertEquals(expected, reconstructed);
    }

    @Test
    void splitBoxPartitionsHugeRegionCompactlyTopDownAndBottomUp() {
        RegionBox huge = RegionBox.fromCorners(
                new BlockCoord(0, 100, 85),
                new BlockCoord(101, 191, 0)
        );
        assertEquals(807_024L, huge.volume());

        List<BuildVolume> topDown = FillVolumeCoalescer.splitBox(huge, "minecraft:air", 32_768, true);
        assertEquals(36, topDown.size());

        long sumVol = 0;
        int prevMaxY = Integer.MAX_VALUE;
        for (BuildVolume v : topDown) {
            assertTrue(v.blockCount() <= 32_768, "Exceeded vanilla cap: " + v.blockCount());
            assertEquals("minecraft:air", v.blockState());
            assertTrue(v.max().y() <= prevMaxY, "Expected top-down Y ordering");
            prevMaxY = v.max().y();
            assertTrue(huge.contains(v.min()) && huge.contains(v.max()));
            sumVol += v.blockCount();
        }
        assertEquals(huge.volume(), sumVol);

        // Verify no pairwise overlap among all 36 cuboids
        for (int i = 0; i < topDown.size(); i++) {
            BuildVolume a = topDown.get(i);
            for (int j = i + 1; j < topDown.size(); j++) {
                BuildVolume b = topDown.get(j);
                boolean overlap = a.min().x() <= b.max().x() && a.max().x() >= b.min().x()
                        && a.min().y() <= b.max().y() && a.max().y() >= b.min().y()
                        && a.min().z() <= b.max().z() && a.max().z() >= b.min().z();
                assertFalse(overlap, "Overlapping split volumes: " + a + " and " + b);
            }
        }

        // Thin slab (100x2x100 = 20,000 <= 32,768) should remain a single fill command
        RegionBox slab = RegionBox.fromCorners(new BlockCoord(0, 64, 0), new BlockCoord(99, 65, 99));
        List<BuildVolume> slabVols = FillVolumeCoalescer.splitBox(slab, "minecraft:stone", 32_768, false);
        assertEquals(1, slabVols.size());
        assertEquals(20_000, slabVols.get(0).blockCount());
    }
}
