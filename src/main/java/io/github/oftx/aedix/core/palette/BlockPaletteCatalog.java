package io.github.oftx.aedix.core.palette;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Curated clean-room catalog of Minecraft building blocks with representative sRGB/OKLab colors,
 * survival availability tiers, exact block-family mappings, and architectural theme presets.
 */
public final class BlockPaletteCatalog {

    public enum Availability {
        COMMON,
        MODERATE,
        RARE,
        CREATIVE_ONLY
    }

    public record BlockEntry(
            String id,
            String hexColor,
            OkLabColor oklab,
            Set<String> tags,
            Availability availability,
            int stackSize
    ) {}

    public record BlockFamily(
            String familyId,
            String displayName,
            Map<String, String> variants
    ) {}

    public record ThemePreset(
            String name,
            String description,
            Map<String, String> roles
    ) {}

    private static final Map<String, BlockEntry> BLOCKS = new LinkedHashMap<>();
    private static final Map<String, BlockFamily> FAMILIES = new LinkedHashMap<>();
    private static final Map<String, String> BLOCK_TO_FAMILY = new LinkedHashMap<>();
    private static final Map<String, ThemePreset> PRESETS = new LinkedHashMap<>();

    static {
        // --- Stone, Slate & Masonry ---
        addBlock("minecraft:deepslate", 0x505052, Availability.COMMON, "stone", "dark");
        addBlock("minecraft:cobbled_deepslate", 0x4D4D50, Availability.COMMON, "stone", "dark", "rough");
        addBlock("minecraft:polished_deepslate", 0x484849, Availability.COMMON, "stone", "dark", "smooth");
        addBlock("minecraft:deepslate_bricks", 0x464647, Availability.COMMON, "stone", "dark", "brick");
        addBlock("minecraft:deepslate_tiles", 0x363637, Availability.COMMON, "stone", "dark", "roof");
        addBlock("minecraft:blackstone", 0x2A2429, Availability.MODERATE, "stone", "dark", "nether");
        addBlock("minecraft:polished_blackstone_bricks", 0x302A31, Availability.MODERATE, "stone", "dark", "brick", "nether");
        addBlock("minecraft:basalt", 0x49484D, Availability.MODERATE, "stone", "dark", "nether");
        addBlock("minecraft:polished_basalt", 0x58585B, Availability.MODERATE, "stone", "trim", "nether");
        addBlock("minecraft:tuff", 0x6C6D66, Availability.COMMON, "stone", "rough");
        addBlock("minecraft:polished_tuff", 0x616763, Availability.COMMON, "stone", "smooth");
        addBlock("minecraft:tuff_bricks", 0x626761, Availability.COMMON, "stone", "brick");
        addBlock("minecraft:cobblestone", 0x7F7F7F, Availability.COMMON, "stone", "rough");
        addBlock("minecraft:mossy_cobblestone", 0x6E765E, Availability.COMMON, "stone", "rough", "mossy");
        addBlock("minecraft:stone", 0x7D7D7D, Availability.COMMON, "stone", "smooth");
        addBlock("minecraft:stone_bricks", 0x7A797A, Availability.COMMON, "stone", "brick");
        addBlock("minecraft:cracked_stone_bricks", 0x767576, Availability.COMMON, "stone", "brick", "rough");
        addBlock("minecraft:mossy_stone_bricks", 0x737969, Availability.COMMON, "stone", "brick", "mossy");
        addBlock("minecraft:smooth_stone", 0x9E9E9E, Availability.COMMON, "stone", "smooth", "trim");
        addBlock("minecraft:andesite", 0x888889, Availability.COMMON, "stone", "rough");
        addBlock("minecraft:polished_andesite", 0x848685, Availability.COMMON, "stone", "smooth", "trim");
        addBlock("minecraft:gravel", 0x837F7E, Availability.COMMON, "stone", "natural", "rough");
        addBlock("minecraft:clay", 0xA0A6B3, Availability.COMMON, "stone", "smooth");
        addBlock("minecraft:diorite", 0xBCBDBC, Availability.COMMON, "stone", "light", "rough");
        addBlock("minecraft:polished_diorite", 0xC0C1C2, Availability.COMMON, "stone", "light", "smooth");
        addBlock("minecraft:calcite", 0xDFE0DC, Availability.MODERATE, "stone", "light", "smooth");
        addBlock("minecraft:quartz_block", 0xEBE5DD, Availability.MODERATE, "stone", "light", "smooth", "modern");
        addBlock("minecraft:smooth_quartz", 0xEDE7DF, Availability.MODERATE, "stone", "light", "smooth", "modern");
        addBlock("minecraft:quartz_bricks", 0xEAE4DC, Availability.MODERATE, "stone", "light", "brick", "modern");
        addBlock("minecraft:granite", 0x956755, Availability.COMMON, "stone", "warm", "rough");
        addBlock("minecraft:polished_granite", 0x9A6A59, Availability.COMMON, "stone", "warm", "smooth");
        addBlock("minecraft:bricks", 0x966153, Availability.COMMON, "stone", "warm", "brick");
        addBlock("minecraft:mud_bricks", 0x89674F, Availability.COMMON, "stone", "warm", "brick");
        addBlock("minecraft:packed_mud", 0x8E6A4F, Availability.COMMON, "stone", "warm", "rough");
        addBlock("minecraft:dripstone_block", 0x866B5C, Availability.COMMON, "stone", "warm", "rough");
        addBlock("minecraft:sandstone", 0xD8CB9B, Availability.COMMON, "stone", "warm", "sand");
        addBlock("minecraft:smooth_sandstone", 0xDFD5AA, Availability.COMMON, "stone", "warm", "sand", "smooth");
        addBlock("minecraft:cut_sandstone", 0xD9CE9F, Availability.COMMON, "stone", "warm", "sand", "trim");
        addBlock("minecraft:red_sandstone", 0xBA631D, Availability.MODERATE, "stone", "warm", "sand");
        addBlock("minecraft:smooth_red_sandstone", 0xB5611F, Availability.MODERATE, "stone", "warm", "sand", "smooth");
        addBlock("minecraft:end_stone", 0xDBDE9E, Availability.MODERATE, "stone", "end");
        addBlock("minecraft:end_stone_bricks", 0xDAE0A2, Availability.MODERATE, "stone", "brick", "end");
        addBlock("minecraft:prismarine", 0x639C97, Availability.MODERATE, "stone", "coastal");
        addBlock("minecraft:prismarine_bricks", 0x63AB9E, Availability.MODERATE, "stone", "brick", "coastal");
        addBlock("minecraft:dark_prismarine", 0x335B4B, Availability.MODERATE, "stone", "roof", "coastal");
        addBlock("minecraft:purpur_block", 0xAA7EAA, Availability.RARE, "stone", "end");

        // --- Woods ---
        addBlock("minecraft:oak_planks", 0xA2824E, Availability.COMMON, "wood", "warm");
        addBlock("minecraft:oak_log", 0x6D5532, Availability.COMMON, "wood", "trim");
        addBlock("minecraft:stripped_oak_log", 0xB19056, Availability.COMMON, "wood", "trim", "warm");
        addBlock("minecraft:spruce_planks", 0x725430, Availability.COMMON, "wood", "dark", "warm");
        addBlock("minecraft:spruce_log", 0x3A2510, Availability.COMMON, "wood", "dark", "trim");
        addBlock("minecraft:stripped_spruce_log", 0x735934, Availability.COMMON, "wood", "dark", "trim");
        addBlock("minecraft:birch_planks", 0xC0AF79, Availability.COMMON, "wood", "light");
        addBlock("minecraft:birch_log", 0xD8D7D2, Availability.COMMON, "wood", "light", "trim");
        addBlock("minecraft:stripped_birch_log", 0xC4B076, Availability.COMMON, "wood", "light", "trim");
        addBlock("minecraft:dark_oak_planks", 0x422B14, Availability.COMMON, "wood", "dark");
        addBlock("minecraft:dark_oak_log", 0x3C2E1A, Availability.COMMON, "wood", "dark", "trim");
        addBlock("minecraft:stripped_dark_oak_log", 0x483824, Availability.COMMON, "wood", "dark", "trim");
        addBlock("minecraft:jungle_planks", 0xA07350, Availability.COMMON, "wood", "warm");
        addBlock("minecraft:acacia_planks", 0xA85A32, Availability.COMMON, "wood", "warm");
        addBlock("minecraft:mangrove_planks", 0x753630, Availability.MODERATE, "wood", "warm", "dark");
        addBlock("minecraft:cherry_planks", 0xE2B2AC, Availability.COMMON, "wood", "light", "pink");
        addBlock("minecraft:cherry_log", 0x36212C, Availability.COMMON, "wood", "dark", "trim");
        addBlock("minecraft:stripped_cherry_log", 0xD79196, Availability.COMMON, "wood", "pink", "trim");
        addBlock("minecraft:bamboo_planks", 0xC1AD50, Availability.COMMON, "wood", "light", "warm");
        addBlock("minecraft:pale_oak_planks", 0xE3D9D8, Availability.MODERATE, "wood", "light");
        addBlock("minecraft:pale_oak_log", 0x574D4B, Availability.MODERATE, "wood", "trim");
        addBlock("minecraft:crimson_planks", 0x653046, Availability.MODERATE, "wood", "nether");
        addBlock("minecraft:warped_planks", 0x2B6863, Availability.MODERATE, "wood", "nether", "coastal");

        // --- Copper ---
        addBlock("minecraft:copper_block", 0xC06B4F, Availability.MODERATE, "copper", "roof", "warm");
        addBlock("minecraft:exposed_copper", 0xA17D67, Availability.MODERATE, "copper", "roof");
        addBlock("minecraft:weathered_copper", 0x6C9A6F, Availability.MODERATE, "copper", "roof");
        addBlock("minecraft:oxidized_copper", 0x52A284, Availability.MODERATE, "copper", "roof", "coastal");
        addBlock("minecraft:cut_copper", 0xBF6A50, Availability.MODERATE, "copper", "roof", "warm");
        addBlock("minecraft:oxidized_cut_copper", 0x4F997E, Availability.MODERATE, "copper", "roof", "coastal");

        // --- Terracotta & Concrete ---
        addBlock("minecraft:terracotta", 0x985E43, Availability.COMMON, "terracotta", "warm");
        addBlock("minecraft:white_terracotta", 0xD1B2A1, Availability.COMMON, "terracotta", "light", "warm");
        addBlock("minecraft:light_gray_terracotta", 0x876A61, Availability.COMMON, "terracotta");
        addBlock("minecraft:brown_terracotta", 0x4D3323, Availability.COMMON, "terracotta", "dark");
        addBlock("minecraft:red_terracotta", 0x8F3D2E, Availability.COMMON, "terracotta", "warm");
        addBlock("minecraft:orange_terracotta", 0xA15325, Availability.COMMON, "terracotta", "warm");
        addBlock("minecraft:yellow_terracotta", 0xBA8523, Availability.COMMON, "terracotta", "warm");
        addBlock("minecraft:cyan_terracotta", 0x565B5B, Availability.COMMON, "terracotta", "dark");
        addBlock("minecraft:white_concrete", 0xCFD5D6, Availability.COMMON, "concrete", "light", "modern");
        addBlock("minecraft:light_gray_concrete", 0x7D7D73, Availability.COMMON, "concrete", "modern");
        addBlock("minecraft:gray_concrete", 0x36393D, Availability.COMMON, "concrete", "dark", "modern");
        addBlock("minecraft:black_concrete", 0x080A0F, Availability.COMMON, "concrete", "dark", "modern");
        addBlock("minecraft:cyan_concrete", 0x157788, Availability.COMMON, "concrete", "coastal", "modern");
        addBlock("minecraft:blue_concrete", 0x2C2E8F, Availability.COMMON, "concrete", "modern");
        addBlock("minecraft:terracotta_powder_placeholder", 0x985E43, Availability.CREATIVE_ONLY, "internal");
        BLOCKS.remove("minecraft:terracotta_powder_placeholder");

        // --- Natural, Glass & Light ---
        addBlock("minecraft:moss_block", 0x596D2D, Availability.COMMON, "natural", "mossy");
        addBlock("minecraft:grass_block", 0x6F9746, Availability.COMMON, "natural");
        addBlock("minecraft:dirt", 0x866043, Availability.COMMON, "natural");
        addBlock("minecraft:sand", 0xDBD3A0, Availability.COMMON, "natural", "sand");
        addBlock("minecraft:snow_block", 0xF9FEFE, Availability.COMMON, "natural", "light");
        addBlock("minecraft:glass", 0xC8E0E8, Availability.COMMON, "glass");
        addBlock("minecraft:tinted_glass", 0x2C262E, Availability.MODERATE, "glass", "dark");
        addBlock("minecraft:white_stained_glass", 0xE6ECEC, Availability.COMMON, "glass", "light");
        addBlock("minecraft:light_gray_stained_glass", 0x9D9D97, Availability.COMMON, "glass");
        addBlock("minecraft:lantern", 0xD99A4E, Availability.COMMON, "light", "warm");
        addBlock("minecraft:soul_lantern", 0x4EC4C8, Availability.MODERATE, "light", "coastal");
        addBlock("minecraft:glowstone", 0xAB8354, Availability.MODERATE, "light", "warm");
        addBlock("minecraft:sea_lantern", 0xACCECC, Availability.RARE, "light", "modern", "coastal");
        addBlock("minecraft:shroomlight", 0xF09246, Availability.MODERATE, "light", "warm");

        // --- Exact Block Families ---
        registerWoodFamily("oak", "Oak", false);
        registerWoodFamily("spruce", "Spruce", false);
        registerWoodFamily("birch", "Birch", false);
        registerWoodFamily("jungle", "Jungle", false);
        registerWoodFamily("acacia", "Acacia", false);
        registerWoodFamily("dark_oak", "Dark Oak", false);
        registerWoodFamily("mangrove", "Mangrove", false);
        registerWoodFamily("cherry", "Cherry", false);
        registerWoodFamily("pale_oak", "Pale Oak", false);
        registerWoodFamily("crimson", "Crimson", true);
        registerWoodFamily("warped", "Warped", true);

        registerFamily("bamboo", "Bamboo", Map.of(
                "full", "minecraft:bamboo_planks",
                "planks", "minecraft:bamboo_planks",
                "block", "minecraft:bamboo_block",
                "stripped_block", "minecraft:stripped_bamboo_block",
                "stairs", "minecraft:bamboo_stairs",
                "slab", "minecraft:bamboo_slab",
                "fence", "minecraft:bamboo_fence",
                "fence_gate", "minecraft:bamboo_fence_gate",
                "door", "minecraft:bamboo_door",
                "trapdoor", "minecraft:bamboo_trapdoor"
        ));

        registerStoneFamily("stone", "Stone", "minecraft:stone", "minecraft:stone_stairs", "minecraft:stone_slab", null);
        registerStoneFamily("cobblestone", "Cobblestone", "minecraft:cobblestone", "minecraft:cobblestone_stairs", "minecraft:cobblestone_slab", "minecraft:cobblestone_wall");
        registerStoneFamily("mossy_cobblestone", "Mossy Cobblestone", "minecraft:mossy_cobblestone", "minecraft:mossy_cobblestone_stairs", "minecraft:mossy_cobblestone_slab", "minecraft:mossy_cobblestone_wall");
        registerStoneFamily("stone_bricks", "Stone Bricks", "minecraft:stone_bricks", "minecraft:stone_brick_stairs", "minecraft:stone_brick_slab", "minecraft:stone_brick_wall");
        registerStoneFamily("mossy_stone_bricks", "Mossy Stone Bricks", "minecraft:mossy_stone_bricks", "minecraft:mossy_stone_brick_stairs", "minecraft:mossy_stone_brick_slab", "minecraft:mossy_stone_brick_wall");
        registerStoneFamily("cobbled_deepslate", "Cobbled Deepslate", "minecraft:cobbled_deepslate", "minecraft:cobbled_deepslate_stairs", "minecraft:cobbled_deepslate_slab", "minecraft:cobbled_deepslate_wall");
        registerStoneFamily("polished_deepslate", "Polished Deepslate", "minecraft:polished_deepslate", "minecraft:polished_deepslate_stairs", "minecraft:polished_deepslate_slab", "minecraft:polished_deepslate_wall");
        registerStoneFamily("deepslate_bricks", "Deepslate Bricks", "minecraft:deepslate_bricks", "minecraft:deepslate_brick_stairs", "minecraft:deepslate_brick_slab", "minecraft:deepslate_brick_wall");
        registerStoneFamily("deepslate_tiles", "Deepslate Tiles", "minecraft:deepslate_tiles", "minecraft:deepslate_tile_stairs", "minecraft:deepslate_tile_slab", "minecraft:deepslate_tile_wall");
        registerStoneFamily("tuff", "Tuff", "minecraft:tuff", "minecraft:tuff_stairs", "minecraft:tuff_slab", "minecraft:tuff_wall");
        registerStoneFamily("polished_tuff", "Polished Tuff", "minecraft:polished_tuff", "minecraft:polished_tuff_stairs", "minecraft:polished_tuff_slab", "minecraft:polished_tuff_wall");
        registerStoneFamily("tuff_bricks", "Tuff Bricks", "minecraft:tuff_bricks", "minecraft:tuff_brick_stairs", "minecraft:tuff_brick_slab", "minecraft:tuff_brick_wall");
        registerStoneFamily("andesite", "Andesite", "minecraft:andesite", "minecraft:andesite_stairs", "minecraft:andesite_slab", "minecraft:andesite_wall");
        registerStoneFamily("polished_andesite", "Polished Andesite", "minecraft:polished_andesite", "minecraft:polished_andesite_stairs", "minecraft:polished_andesite_slab", null);
        registerStoneFamily("diorite", "Diorite", "minecraft:diorite", "minecraft:diorite_stairs", "minecraft:diorite_slab", "minecraft:diorite_wall");
        registerStoneFamily("polished_diorite", "Polished Diorite", "minecraft:polished_diorite", "minecraft:polished_diorite_stairs", "minecraft:polished_diorite_slab", null);
        registerStoneFamily("granite", "Granite", "minecraft:granite", "minecraft:granite_stairs", "minecraft:granite_slab", "minecraft:granite_wall");
        registerStoneFamily("polished_granite", "Polished Granite", "minecraft:polished_granite", "minecraft:polished_granite_stairs", "minecraft:polished_granite_slab", null);
        registerStoneFamily("bricks", "Bricks", "minecraft:bricks", "minecraft:brick_stairs", "minecraft:brick_slab", "minecraft:brick_wall");
        registerStoneFamily("mud_bricks", "Mud Bricks", "minecraft:mud_bricks", "minecraft:mud_brick_stairs", "minecraft:mud_brick_slab", "minecraft:mud_brick_wall");
        registerStoneFamily("sandstone", "Sandstone", "minecraft:sandstone", "minecraft:sandstone_stairs", "minecraft:sandstone_slab", "minecraft:sandstone_wall");
        registerStoneFamily("smooth_sandstone", "Smooth Sandstone", "minecraft:smooth_sandstone", "minecraft:smooth_sandstone_stairs", "minecraft:smooth_sandstone_slab", null);
        registerStoneFamily("red_sandstone", "Red Sandstone", "minecraft:red_sandstone", "minecraft:red_sandstone_stairs", "minecraft:red_sandstone_slab", "minecraft:red_sandstone_wall");
        registerStoneFamily("quartz", "Quartz", "minecraft:quartz_block", "minecraft:quartz_stairs", "minecraft:quartz_slab", null);
        registerStoneFamily("smooth_quartz", "Smooth Quartz", "minecraft:smooth_quartz", "minecraft:smooth_quartz_stairs", "minecraft:smooth_quartz_slab", null);
        registerStoneFamily("blackstone", "Blackstone", "minecraft:blackstone", "minecraft:blackstone_stairs", "minecraft:blackstone_slab", "minecraft:blackstone_wall");
        registerStoneFamily("polished_blackstone_bricks", "Polished Blackstone Bricks", "minecraft:polished_blackstone_bricks", "minecraft:polished_blackstone_brick_stairs", "minecraft:polished_blackstone_brick_slab", "minecraft:polished_blackstone_brick_wall");
        registerStoneFamily("prismarine", "Prismarine", "minecraft:prismarine", "minecraft:prismarine_stairs", "minecraft:prismarine_slab", "minecraft:prismarine_wall");
        registerStoneFamily("prismarine_bricks", "Prismarine Bricks", "minecraft:prismarine_bricks", "minecraft:prismarine_brick_stairs", "minecraft:prismarine_brick_slab", null);
        registerStoneFamily("dark_prismarine", "Dark Prismarine", "minecraft:dark_prismarine", "minecraft:dark_prismarine_stairs", "minecraft:dark_prismarine_slab", null);
        registerStoneFamily("end_stone_bricks", "End Stone Bricks", "minecraft:end_stone_bricks", "minecraft:end_stone_brick_stairs", "minecraft:end_stone_brick_slab", "minecraft:end_stone_brick_wall");
        registerStoneFamily("cut_copper", "Cut Copper", "minecraft:cut_copper", "minecraft:cut_copper_stairs", "minecraft:cut_copper_slab", null);
        registerStoneFamily("oxidized_cut_copper", "Oxidized Cut Copper", "minecraft:oxidized_cut_copper", "minecraft:oxidized_cut_copper_stairs", "minecraft:oxidized_cut_copper_slab", null);

        // --- Architectural Theme Presets ---
        registerPreset("medieval_oak_stone", "Classic oak & cobblestone medieval cottage palette", Map.of(
                "foundation", "minecraft:cobblestone",
                "wall", "minecraft:oak_planks",
                "wall_accent", "minecraft:calcite",
                "trim", "minecraft:oak_log",
                "roof", "minecraft:spruce_stairs",
                "floor", "minecraft:oak_planks",
                "window", "minecraft:glass_pane",
                "light", "minecraft:lantern"
        ));
        registerPreset("nordic_spruce_deepslate", "Dark timber & deepslate Nordic lodge palette", Map.of(
                "foundation", "minecraft:cobbled_deepslate",
                "wall", "minecraft:spruce_planks",
                "wall_accent", "minecraft:stripped_spruce_log",
                "trim", "minecraft:spruce_log",
                "roof", "minecraft:deepslate_tile_stairs",
                "floor", "minecraft:dark_oak_planks",
                "window", "minecraft:light_gray_stained_glass_pane",
                "light", "minecraft:lantern"
        ));
        registerPreset("desert_sandstone", "Warm sandstone & terracotta desert courtyard palette", Map.of(
                "foundation", "minecraft:cut_sandstone",
                "wall", "minecraft:smooth_sandstone",
                "wall_accent", "minecraft:white_terracotta",
                "trim", "minecraft:stripped_acacia_log",
                "roof", "minecraft:red_sandstone_slab",
                "floor", "minecraft:sandstone",
                "window", "minecraft:acacia_fence",
                "light", "minecraft:lantern"
        ));
        registerPreset("cherry_garden", "Soft pink cherry timber & calcite pavilion palette", Map.of(
                "foundation", "minecraft:stone_bricks",
                "wall", "minecraft:calcite",
                "wall_accent", "minecraft:cherry_planks",
                "trim", "minecraft:cherry_log",
                "roof", "minecraft:deepslate_brick_stairs",
                "floor", "minecraft:birch_planks",
                "window", "minecraft:white_stained_glass_pane",
                "light", "minecraft:lantern"
        ));
        registerPreset("coastal_prismarine", "Oxidized copper & prismarine coastal lighthouse palette", Map.of(
                "foundation", "minecraft:prismarine_bricks",
                "wall", "minecraft:calcite",
                "wall_accent", "minecraft:polished_diorite",
                "trim", "minecraft:spruce_log",
                "roof", "minecraft:oxidized_cut_copper_stairs",
                "floor", "minecraft:birch_planks",
                "window", "minecraft:glass_pane",
                "light", "minecraft:sea_lantern"
        ));
        registerPreset("modern_quartz_concrete", "Clean minimalist quartz & dark concrete villa palette", Map.of(
                "foundation", "minecraft:gray_concrete",
                "wall", "minecraft:smooth_quartz",
                "wall_accent", "minecraft:white_concrete",
                "trim", "minecraft:dark_oak_planks",
                "roof", "minecraft:smooth_quartz_slab",
                "floor", "minecraft:polished_andesite",
                "window", "minecraft:tinted_glass",
                "light", "minecraft:sea_lantern"
        ));
    }

    private BlockPaletteCatalog() {
    }

    public static Optional<BlockEntry> findBlock(String blockId) {
        if (blockId == null || blockId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(BLOCKS.get(normalizeId(blockId)));
    }

    public static List<BlockEntry> allBlocks() {
        return List.copyOf(BLOCKS.values());
    }

    public static Optional<BlockFamily> findFamilyForBlockOrName(String query) {
        if (query == null || query.isBlank()) {
            return Optional.empty();
        }
        String trimmed = query.trim().toLowerCase();
        if (FAMILIES.containsKey(trimmed)) {
            return Optional.of(FAMILIES.get(trimmed));
        }
        String normalized = normalizeId(trimmed);
        String famId = BLOCK_TO_FAMILY.get(normalized);
        if (famId != null) {
            return Optional.ofNullable(FAMILIES.get(famId));
        }
        String stripped = normalized.startsWith("minecraft:") ? normalized.substring("minecraft:".length()) : normalized;
        return Optional.ofNullable(FAMILIES.get(stripped));
    }

    public static List<ThemePreset> allPresets() {
        return List.copyOf(PRESETS.values());
    }

    public static Optional<ThemePreset> findPreset(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(PRESETS.get(name.trim().toLowerCase()));
    }

    public static int defaultStackSize(String baseBlockId) {
        BlockEntry entry = BLOCKS.get(normalizeId(baseBlockId));
        if (entry != null) {
            return entry.stackSize();
        }
        String path = baseBlockId.contains(":") ? baseBlockId.substring(baseBlockId.indexOf(':') + 1) : baseBlockId;
        if (path.endsWith("_sign") || path.endsWith("_hanging_sign") || path.endsWith("_banner")) {
            return 16;
        }
        if (path.endsWith("_bed") || path.endsWith("_shulker_box")) {
            return 1;
        }
        return 64;
    }

    public static Availability availabilityOf(String baseBlockId) {
        BlockEntry entry = BLOCKS.get(normalizeId(baseBlockId));
        return entry != null ? entry.availability() : Availability.COMMON;
    }

    private static void addBlock(String id, int rgbHex, Availability availability, String... tags) {
        String hex = String.format("#%06X", rgbHex & 0xFFFFFF);
        BLOCKS.put(id, new BlockEntry(id, hex, OkLabColor.fromRgbHex(rgbHex), Set.of(tags), availability, 64));
    }

    private static void registerWoodFamily(String wood, String display, boolean netherStem) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("full", "minecraft:" + wood + "_planks");
        v.put("planks", "minecraft:" + wood + "_planks");
        v.put("log", "minecraft:" + wood + (netherStem ? "_stem" : "_log"));
        v.put("stripped_log", "minecraft:stripped_" + wood + (netherStem ? "_stem" : "_log"));
        v.put("stairs", "minecraft:" + wood + "_stairs");
        v.put("slab", "minecraft:" + wood + "_slab");
        v.put("fence", "minecraft:" + wood + "_fence");
        v.put("fence_gate", "minecraft:" + wood + "_fence_gate");
        v.put("door", "minecraft:" + wood + "_door");
        v.put("trapdoor", "minecraft:" + wood + "_trapdoor");
        registerFamily(wood, display, v);
    }

    private static void registerStoneFamily(String id, String display, String full, String stairs, String slab, String wall) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("full", full);
        if (stairs != null) v.put("stairs", stairs);
        if (slab != null) v.put("slab", slab);
        if (wall != null) v.put("wall", wall);
        registerFamily(id, display, v);
    }

    private static void registerFamily(String id, String display, Map<String, String> variants) {
        BlockFamily fam = new BlockFamily(id, display, Collections.unmodifiableMap(new LinkedHashMap<>(variants)));
        FAMILIES.put(id, fam);
        for (String blockId : variants.values()) {
            BLOCK_TO_FAMILY.put(blockId, id);
        }
    }

    private static void registerPreset(String name, String description, Map<String, String> roles) {
        PRESETS.put(name, new ThemePreset(name, description, Collections.unmodifiableMap(new LinkedHashMap<>(roles))));
    }

    private static String normalizeId(String raw) {
        String s = raw.trim().toLowerCase();
        int bracket = s.indexOf('[');
        if (bracket >= 0) {
            s = s.substring(0, bracket);
        }
        return s.contains(":") ? s : "minecraft:" + s;
    }
}
