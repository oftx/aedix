package io.github.oftx.aedix.core.terrain;

import java.util.Set;

/**
 * Pure-Java classifier identifying air, fluids (water/lava), and surface vegetation/clutter
 * that should be ignored when computing ground elevation.
 */
public final class BlockClassifier {

    private static final Set<String> EXACT_AIR = Set.of(
            "minecraft:air",
            "minecraft:cave_air",
            "minecraft:void_air",
            "minecraft:light"
    );

    private static final Set<String> EXACT_WATER = Set.of(
            "minecraft:water",
            "minecraft:bubble_column",
            "minecraft:kelp",
            "minecraft:kelp_plant",
            "minecraft:seagrass",
            "minecraft:tall_seagrass"
    );

    private static final Set<String> EXACT_VEGETATION = Set.of(
            "minecraft:short_grass",
            "minecraft:tall_grass",
            "minecraft:fern",
            "minecraft:large_fern",
            "minecraft:dead_bush",
            "minecraft:sweet_berry_bush",
            "minecraft:bush",
            "minecraft:firefly_bush",
            "minecraft:leaf_litter",
            "minecraft:wildflowers",
            "minecraft:vine",
            "minecraft:glow_lichen",
            "minecraft:bamboo",
            "minecraft:bamboo_sapling",
            "minecraft:sugar_cane",
            "minecraft:cactus",
            "minecraft:lily_pad",
            "minecraft:moss_carpet",
            "minecraft:pink_petals",
            "minecraft:snow",
            "minecraft:powder_snow",
            "minecraft:brown_mushroom",
            "minecraft:red_mushroom",
            "minecraft:dandelion",
            "minecraft:poppy",
            "minecraft:blue_orchid",
            "minecraft:allium",
            "minecraft:azure_bluet",
            "minecraft:oxeye_daisy",
            "minecraft:cornflower",
            "minecraft:lily_of_the_valley",
            "minecraft:wither_rose",
            "minecraft:sunflower",
            "minecraft:lilac",
            "minecraft:rose_bush",
            "minecraft:peony",
            "minecraft:torchflower",
            "minecraft:pitcher_plant",
            "minecraft:hanging_roots",
            "minecraft:big_dripleaf",
            "minecraft:small_dripleaf",
            "minecraft:spore_blossom",
            "minecraft:azalea",
            "minecraft:flowering_azalea"
    );

    private BlockClassifier() {
    }

    public static boolean isAir(String blockId) {
        if (blockId == null || blockId.isEmpty()) {
            return true;
        }
        return EXACT_AIR.contains(blockId) || blockId.endsWith(":air");
    }

    public static boolean isWater(String blockId) {
        if (blockId == null) {
            return false;
        }
        return EXACT_WATER.contains(blockId) || blockId.endsWith(":water");
    }

    public static boolean isLava(String blockId) {
        if (blockId == null) {
            return false;
        }
        return "minecraft:lava".equals(blockId) || blockId.endsWith(":lava");
    }

    public static boolean isFluid(String blockId) {
        return isWater(blockId) || isLava(blockId);
    }

    public static boolean isVegetationOrClutter(String blockId) {
        if (blockId == null || blockId.isEmpty()) {
            return false;
        }
        if (EXACT_VEGETATION.contains(blockId)) {
            return true;
        }
        String path = stripNamespace(blockId);
        return path.endsWith("_leaves")
                || path.endsWith("_sapling")
                || path.endsWith("_tulip")
                || path.endsWith("_flower")
                || path.endsWith("_flowers")
                || path.endsWith("_bush")
                || path.endsWith("_vines")
                || path.endsWith("_vines_plant")
                || path.endsWith("_mushroom")
                || path.endsWith("_fungus")
                || path.endsWith("_roots")
                || path.endsWith("_sprouts")
                || path.endsWith("_grass")
                || path.endsWith("_fern")
                || path.endsWith("_blossom")
                || path.endsWith("_petals");
    }

    private static String stripNamespace(String blockId) {
        int colon = blockId.indexOf(':');
        return colon >= 0 ? blockId.substring(colon + 1) : blockId;
    }

    /**
     * Returns true for blocks that do not visually occlude adjacent solid faces (air, fluids,
     * vegetation, glass, torches, panes, etc.), used to identify exposed surface voxels.
     */
    public static boolean isTransparentOrPassable(String blockId) {
        if (isAir(blockId) || isFluid(blockId) || isVegetationOrClutter(blockId)) {
            return true;
        }
        String path = stripNamespace(blockId);
        return path.equals("glass")
                || path.endsWith("_glass")
                || path.endsWith("_glass_pane")
                || path.equals("glass_pane")
                || path.equals("iron_bars")
                || path.equals("chain")
                || path.equals("iron_chain")
                || path.equals("torch")
                || path.endsWith("_torch")
                || path.equals("lantern")
                || path.endsWith("_lantern")
                || path.endsWith("_carpet")
                || path.endsWith("_sign")
                || path.endsWith("_button")
                || path.equals("ladder")
                || path.equals("cobweb")
                || path.equals("scaffolding");
    }

    /**
     * Returns true when a block is clearly a crafted or player-placed architectural/functional block
     * rather than natural terrain, fluids, or flora.
     */
    public static boolean isManMade(String blockId) {
        if (isAir(blockId) || isFluid(blockId) || isVegetationOrClutter(blockId)) {
            return false;
        }
        String path = stripNamespace(blockId);
        if (path.endsWith("_planks")
                || path.endsWith("_stairs")
                || path.endsWith("_slab")
                || path.endsWith("_wall")
                || path.endsWith("_fence")
                || path.endsWith("_fence_gate")
                || path.endsWith("_door")
                || path.endsWith("_trapdoor")
                || path.endsWith("_bricks")
                || path.endsWith("_concrete")
                || path.endsWith("_concrete_powder")
                || path.endsWith("_wool")
                || path.endsWith("_carpet")
                || path.endsWith("_glass")
                || path.endsWith("_glass_pane")
                || path.endsWith("_bed")
                || path.endsWith("_banner")
                || path.endsWith("_shulker_box")
                || path.endsWith("_glazed_terracotta")
                || path.startsWith("polished_")
                || path.startsWith("smooth_")
                || path.startsWith("chiseled_")
                || path.startsWith("cut_")
                || path.startsWith("stripped_")
                || path.startsWith("waxed_")) {
            return true;
        }
        return path.equals("cobblestone")
                || path.equals("mossy_cobblestone")
                || path.equals("bricks")
                || path.equals("glass")
                || path.equals("glass_pane")
                || path.equals("bookshelf")
                || path.equals("chest")
                || path.equals("trapped_chest")
                || path.equals("ender_chest")
                || path.equals("barrel")
                || path.equals("crafting_table")
                || path.equals("furnace")
                || path.equals("blast_furnace")
                || path.equals("smoker")
                || path.equals("anvil")
                || path.equals("lantern")
                || path.equals("soul_lantern")
                || path.equals("torch")
                || path.equals("iron_bars")
                || path.equals("ladder")
                || path.equals("scaffolding")
                || path.equals("hay_block")
                || path.equals("quartz_block")
                || path.equals("purpur_block");
    }
}
