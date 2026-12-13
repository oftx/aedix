package io.github.oftx.aedix.core.lint;

import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.core.terrain.TerrainSampler;
import io.github.oftx.aedix.core.terrain.TerrainSnapshot;
import io.github.oftx.aedix.world.WorldReader;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArchitecturalLinterTest {

    @Test
    void detectsFloatingBlocksAndBlockedDoorwayAndUnreachableRoom() {
        RegionBox region = RegionBox.fromCorners(new BlockCoord(0, 64, 0), new BlockCoord(11, 75, 11));
        WorldReader flatDryWorld = new WorldReader() {
            @Override public boolean isWorldLoaded() { return true; }
            @Override public String currentDimensionId() { return "minecraft:overworld"; }
            @Override public int minBuildY() { return -64; }
            @Override public int maxBuildY() { return 319; }
            @Override public String getBlockId(BlockCoord c) { return c.y() <= 64 ? "minecraft:grass_block" : "minecraft:air"; }
            @Override public String getBlockStateString(BlockCoord c) { return getBlockId(c); }
        };
        TerrainSnapshot terrain = TerrainSampler.sample(flatDryWorld, region);

        Map<BlockCoord, String> blocks = new LinkedHashMap<>();
        // Grounded 5x5 sealed box with roof at y=4, floor at y=0 (no door -> interior unreachable)
        for (int x = 1; x <= 5; x++) {
            for (int z = 1; z <= 5; z++) {
                blocks.put(new BlockCoord(x, 0, z), "minecraft:stone_bricks");
                blocks.put(new BlockCoord(x, 4, z), "minecraft:oak_planks");
                if (x == 1 || x == 5 || z == 1 || z == 5) {
                    for (int y = 1; y <= 3; y++) {
                        blocks.put(new BlockCoord(x, y, z), "minecraft:oak_planks");
                    }
                }
            }
        }
        // Floating disconnected block at y=7
        blocks.put(new BlockCoord(9, 7, 9), "minecraft:stone_bricks");
        // Doorway with blocked block right in front of it
        blocks.put(new BlockCoord(3, 1, 5), "minecraft:oak_door[facing=south,half=lower]");
        blocks.put(new BlockCoord(3, 2, 5), "minecraft:oak_door[facing=south,half=upper]");
        blocks.put(new BlockCoord(3, 1, 6), "minecraft:cobblestone");

        var report = ArchitecturalLinter.lint(blocks, region, terrain, Set.of(), 50);
        assertFalse(report.passed());
        assertTrue(report.issues().stream().anyMatch(i -> i.rule().equals("floating_support") && i.severity() == ArchitecturalLinter.Severity.ERROR));
        assertTrue(report.issues().stream().anyMatch(i -> i.rule().equals("headroom") && i.severity() == ArchitecturalLinter.Severity.ERROR));
    }

    @Test
    void passesCleanGroundedHouseWithClearDoorway() {
        RegionBox region = RegionBox.fromCorners(new BlockCoord(0, 64, 0), new BlockCoord(9, 73, 9));
        Map<BlockCoord, String> blocks = new LinkedHashMap<>();
        for (int x = 1; x <= 5; x++) {
            for (int z = 1; z <= 5; z++) {
                blocks.put(new BlockCoord(x, 0, z), "minecraft:stone_bricks");
                blocks.put(new BlockCoord(x, 4, z), "minecraft:oak_planks");
                if (x == 1 || x == 5 || z == 1 || z == 5) {
                    for (int y = 1; y <= 3; y++) {
                        blocks.put(new BlockCoord(x, y, z), "minecraft:oak_planks");
                    }
                }
            }
        }
        blocks.put(new BlockCoord(3, 1, 5), "minecraft:oak_door[facing=south,half=lower]");
        blocks.put(new BlockCoord(3, 2, 5), "minecraft:oak_door[facing=south,half=upper]");

        var report = ArchitecturalLinter.lint(blocks, region, null, Set.of(), 50);
        assertTrue(report.passed());
        assertEquals(0, report.errorCount());
        assertEquals(0, report.warningCount());
    }

    @Test
    void detectsHalfSlabGapsPaneCornerGapsSwappedChestsAndInvalidBlockIds() {
        Map<BlockCoord, String> blocks = new LinkedHashMap<>();

        // 1. Bottom half-slab with fence on top -> 0.5-block floating gap
        blocks.put(new BlockCoord(5, 8, 5), "minecraft:spruce_slab[type=bottom]");
        blocks.put(new BlockCoord(5, 9, 5), "minecraft:oak_fence");

        // 2. Top half-slab with hanging lantern directly below -> 0.5-block floating gap
        blocks.put(new BlockCoord(0, 4, 4), "minecraft:spruce_slab[type=top]");
        blocks.put(new BlockCoord(0, 3, 4), "minecraft:lantern[hanging=true]");

        // 3. Curved wall: glass_pane at (4, 2, 9) beside diagonal oak_wood pillar at (3, 2, 8)
        blocks.put(new BlockCoord(3, 2, 8), "minecraft:oak_wood");
        blocks.put(new BlockCoord(4, 2, 9), "minecraft:glass_pane[east=true,west=true]");
        blocks.put(new BlockCoord(5, 2, 9), "minecraft:glass_pane[east=true,west=true]");
        blocks.put(new BlockCoord(6, 2, 9), "minecraft:oak_planks");

        // 4. Swapped double chest halves (facing=north: x=4 should be left, x=5 should be right)
        blocks.put(new BlockCoord(4, 1, 4), "minecraft:chest[facing=north,type=right]");
        blocks.put(new BlockCoord(5, 1, 4), "minecraft:chest[facing=north,type=left]");

        // 5. Legacy renamed block ID (minecraft:chain -> minecraft:iron_chain) + custom unknown block
        blocks.put(new BlockCoord(5, 7, 5), "minecraft:chain");
        blocks.put(new BlockCoord(6, 7, 5), "minecraft:nonexistent_block");

        var report = ArchitecturalLinter.lint(
                blocks,
                null,
                new BlockCoord(0, 0, 0),
                null,
                ArchitecturalLinter.PREVIEW_RULES,
                50,
                id -> !id.equals("minecraft:nonexistent_block")
        );

        assertFalse(report.passed());
        assertEquals(2, report.issues().stream().filter(i -> i.rule().equals("half_slab_gap")).count());
        assertTrue(report.issues().stream().anyMatch(i -> i.rule().equals("pane_corner_gap") && i.coord().equals(new BlockCoord(4, 2, 9))));
        assertTrue(report.issues().stream().anyMatch(i -> i.rule().equals("multiblock_pairing") && i.message().contains("swapped")));
        assertTrue(report.issues().stream().anyMatch(i -> i.rule().equals("block_id_validity") && i.suggestion().contains("minecraft:iron_chain")));
        assertTrue(report.issues().stream().anyMatch(i -> i.rule().equals("block_id_validity") && i.message().contains("minecraft:nonexistent_block")));
    }

    @Test
    void passesProperlyPairedDoubleChestAndFramedWindowAndFullSlabSupports() {
        Map<BlockCoord, String> blocks = new LinkedHashMap<>();
        blocks.put(new BlockCoord(5, 8, 5), "minecraft:spruce_planks");
        blocks.put(new BlockCoord(5, 9, 5), "minecraft:oak_fence");
        blocks.put(new BlockCoord(0, 4, 4), "minecraft:spruce_planks");
        blocks.put(new BlockCoord(0, 3, 4), "minecraft:lantern[hanging=true]");
        blocks.put(new BlockCoord(3, 2, 8), "minecraft:oak_wood");
        blocks.put(new BlockCoord(4, 2, 9), "minecraft:oak_planks");
        blocks.put(new BlockCoord(5, 2, 9), "minecraft:glass_pane[east=true,west=true]");
        blocks.put(new BlockCoord(6, 2, 9), "minecraft:oak_planks");
        blocks.put(new BlockCoord(4, 1, 4), "minecraft:chest[facing=north,type=left]");
        blocks.put(new BlockCoord(5, 1, 4), "minecraft:chest[facing=north,type=right]");
        blocks.put(new BlockCoord(5, 7, 5), "minecraft:iron_chain");

        var warnings = ArchitecturalLinter.quickPreviewWarnings(blocks, id -> true, 20);
        assertTrue(warnings.isEmpty(), "Expected no warnings but got: " + warnings);
    }
}
