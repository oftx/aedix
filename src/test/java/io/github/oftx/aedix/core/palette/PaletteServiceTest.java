package io.github.oftx.aedix.core.palette;

import io.github.oftx.aedix.core.model.BlockCoord;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaletteServiceTest {

    @Test
    @SuppressWarnings("unchecked")
    void generatesPerceptuallySmoothOkLabGradient() {
        Map<String, Object> grad = PaletteService.gradient("minecraft:deepslate_bricks", "minecraft:calcite", 5, "survival", "stone");
        List<String> blocks = (List<String>) grad.get("blocks");
        assertEquals(5, blocks.size());
        assertEquals("minecraft:deepslate_bricks", blocks.get(0));
        assertEquals("minecraft:calcite", blocks.get(4));
        // Monotonic lightness increase from dark deepslate to bright calcite
        double prevL = -1.0;
        for (String id : blocks) {
            double l = BlockPaletteCatalog.findBlock(id).orElseThrow().oklab().l();
            assertTrue(l >= prevL - 0.05, "Expected smoothly increasing lightness at " + id);
            prevL = l;
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void resolvesExactFamiliesAndColorMatchedFallbacks() {
        Map<String, Object> stoneFam = PaletteService.family("minecraft:stone_bricks");
        Map<String, String> variants = (Map<String, String>) stoneFam.get("variants");
        assertEquals("minecraft:stone_brick_stairs", variants.get("stairs"));
        assertEquals("minecraft:stone_brick_wall", variants.get("wall"));

        Map<String, Object> quartzFam = PaletteService.family("minecraft:quartz_block");
        Map<String, String> fallbacks = (Map<String, String>) quartzFam.get("color_matched_fallbacks");
        assertNotNull(fallbacks);
        assertFalse(fallbacks.get("wall").isBlank());
    }

    @Test
    @SuppressWarnings("unchecked")
    void computesSurvivalMaterialBillWithShulkersAndDoors() {
        Map<BlockCoord, String> blocks = new LinkedHashMap<>();
        for (int i = 0; i < 70; i++) {
            blocks.put(new BlockCoord(i, 0, 0), "minecraft:oak_planks");
        }
        blocks.put(new BlockCoord(0, 1, 0), "minecraft:oak_door[half=lower,facing=north]");
        blocks.put(new BlockCoord(0, 2, 0), "minecraft:oak_door[half=upper,facing=north]");
        blocks.put(new BlockCoord(1, 1, 0), "minecraft:stone_brick_slab[type=double]");

        Map<String, Object> bill = PaletteService.materialBill(blocks, "scene");
        assertEquals(73, bill.get("total_items")); // 70 planks + 1 door + 2 slabs
        assertEquals(3, bill.get("unique_materials"));
        assertEquals(1, bill.get("total_shulker_boxes_needed"));
        List<Map<String, Object>> materials = (List<Map<String, Object>>) bill.get("materials");
        assertEquals("minecraft:oak_planks", materials.get(0).get("block"));
        assertEquals(1, materials.get(0).get("stacks"));
        assertEquals(6, materials.get(0).get("remainder"));
    }
}
