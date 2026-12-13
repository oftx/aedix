package io.github.oftx.aedix.core.palette;

import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixException.ErrorCode;
import io.github.oftx.aedix.core.geometry.BlockStateUtil;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.palette.BlockPaletteCatalog.Availability;
import io.github.oftx.aedix.core.palette.BlockPaletteCatalog.BlockEntry;
import io.github.oftx.aedix.core.palette.BlockPaletteCatalog.BlockFamily;
import io.github.oftx.aedix.core.palette.BlockPaletteCatalog.ThemePreset;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Provides OKLab material gradient generation, exact block-family lookups with nearest-color fallbacks,
 * architectural theme presets, and survival material bills with shulker-box conversion.
 */
public final class PaletteService {

    private static final int SLOTS_PER_SHULKER = 27;

    private PaletteService() {
    }

    public static Map<String, Object> gradient(String fromBlock, String toBlock, int steps, String scope, String requiredTag) {
        if (steps < 2 || steps > 12) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "steps must be between 2 and 12 (got " + steps + ")");
        }
        BlockEntry start = BlockPaletteCatalog.findBlock(fromBlock)
                .orElseThrow(() -> new AedixException(ErrorCode.INVALID_BLOCK, "Unknown palette block: " + fromBlock));
        BlockEntry end = BlockPaletteCatalog.findBlock(toBlock)
                .orElseThrow(() -> new AedixException(ErrorCode.INVALID_BLOCK, "Unknown palette block: " + toBlock));

        boolean survivalOnly = scope == null || scope.isBlank() || scope.equalsIgnoreCase("survival");
        String tagFilter = (requiredTag == null || requiredTag.isBlank()) ? null : requiredTag.trim().toLowerCase();

        List<BlockEntry> pool = new ArrayList<>();
        for (BlockEntry e : BlockPaletteCatalog.allBlocks()) {
            if (survivalOnly && e.availability() == Availability.CREATIVE_ONLY) {
                continue;
            }
            if (e.tags().contains("glass") || e.tags().contains("light")) {
                continue;
            }
            if (tagFilter != null && !e.tags().contains(tagFilter) && !e.id().equals(start.id()) && !e.id().equals(end.id())) {
                continue;
            }
            pool.add(e);
        }

        List<BlockEntry> chosen = new ArrayList<>(steps);
        Set<String> used = new HashSet<>();
        chosen.add(start);
        used.add(start.id());

        for (int i = 1; i < steps - 1; i++) {
            double t = (double) i / (steps - 1);
            OkLabColor target = start.oklab().lerp(end.oklab(), t);
            BlockEntry best = null;
            double bestDist = Double.MAX_VALUE;
            for (BlockEntry candidate : pool) {
                if (used.contains(candidate.id()) || candidate.id().equals(end.id())) {
                    continue;
                }
                double d = candidate.oklab().distanceTo(target);
                if (d < bestDist) {
                    bestDist = d;
                    best = candidate;
                }
            }
            if (best == null) {
                // Fallback: allow reuse if filtered pool is smaller than steps
                best = pool.stream()
                        .min(Comparator.comparingDouble(c -> c.oklab().distanceTo(target)))
                        .orElse(start);
            }
            chosen.add(best);
            used.add(best.id());
        }
        chosen.add(end);

        List<Map<String, Object>> stops = new ArrayList<>(chosen.size());
        for (int i = 0; i < chosen.size(); i++) {
            BlockEntry e = chosen.get(i);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("index", i);
            item.put("block", e.id());
            item.put("hex", e.hexColor());
            item.put("availability", e.availability().name().toLowerCase());
            stops.add(item);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", start.id());
        out.put("to", end.id());
        out.put("steps", steps);
        out.put("scope", survivalOnly ? "survival" : "all");
        out.put("blocks", chosen.stream().map(BlockEntry::id).toList());
        out.put("stops", stops);
        return out;
    }

    public static Map<String, Object> family(String blockOrFamily) {
        BlockFamily fam = BlockPaletteCatalog.findFamilyForBlockOrName(blockOrFamily)
                .orElseThrow(() -> new AedixException(ErrorCode.INVALID_ARGUMENT,
                        "No known block family for: " + blockOrFamily));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("family_id", fam.familyId());
        out.put("display_name", fam.displayName());
        out.put("variants", fam.variants());

        // If wall or fence is missing, suggest nearest-color wall from another stone family
        Map<String, String> fallbacks = new LinkedHashMap<>();
        String fullId = fam.variants().get("full");
        if (fullId != null && !fam.variants().containsKey("wall") && !fam.variants().containsKey("fence")) {
            BlockPaletteCatalog.findBlock(fullId).ifPresent(base -> {
                String nearestWall = findNearestWallFallback(base);
                if (nearestWall != null) {
                    fallbacks.put("wall", nearestWall);
                }
            });
        }
        if (!fallbacks.isEmpty()) {
            out.put("color_matched_fallbacks", fallbacks);
        }
        return out;
    }

    public static Map<String, Object> presets(String presetName) {
        if (presetName != null && !presetName.isBlank()) {
            ThemePreset preset = BlockPaletteCatalog.findPreset(presetName)
                    .orElseThrow(() -> new AedixException(ErrorCode.INVALID_ARGUMENT,
                            "Unknown theme preset: " + presetName));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("name", preset.name());
            out.put("description", preset.description());
            out.put("roles", preset.roles());
            return out;
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (ThemePreset p : BlockPaletteCatalog.allPresets()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", p.name());
            m.put("description", p.description());
            m.put("roles", p.roles());
            list.add(m);
        }
        return Map.of("presets", list);
    }

    public static Map<String, Object> materialBill(Map<BlockCoord, String> blocks, String scopeLabel) {
        Map<String, Integer> itemCounts = new HashMap<>();
        Map<String, Integer> doorHalves = new HashMap<>();

        for (String state : blocks.values()) {
            if (state == null || state.isBlank() || BlockStateUtil.isAir(state)) {
                continue;
            }
            String baseId = BlockStateUtil.baseId(state);
            if (BlockStateUtil.isDoor(state)) {
                doorHalves.merge(baseId, 1, Integer::sum);
            } else if (BlockStateUtil.isDoubleSlab(state)) {
                itemCounts.merge(baseId, 2, Integer::sum);
            } else {
                itemCounts.merge(baseId, 1, Integer::sum);
            }
        }
        for (Map.Entry<String, Integer> e : doorHalves.entrySet()) {
            itemCounts.merge(e.getKey(), (e.getValue() + 1) / 2, Integer::sum);
        }

        List<Map.Entry<String, Integer>> sorted = itemCounts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .toList();

        List<Map<String, Object>> items = new ArrayList<>(sorted.size());
        int totalItems = 0;
        int totalSlots = 0;

        for (Map.Entry<String, Integer> e : sorted) {
            String blockId = e.getKey();
            int count = e.getValue();
            int stackSize = BlockPaletteCatalog.defaultStackSize(blockId);
            int fullStacks = count / stackSize;
            int remainder = count % stackSize;
            int slotsNeeded = (count + stackSize - 1) / stackSize;
            double shulkers = Math.round(((double) slotsNeeded / SLOTS_PER_SHULKER) * 100.0) / 100.0;

            totalItems += count;
            totalSlots += slotsNeeded;

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("block", blockId);
            row.put("count", count);
            row.put("stack_size", stackSize);
            row.put("stacks", fullStacks);
            row.put("remainder", remainder);
            row.put("inventory_slots", slotsNeeded);
            row.put("shulker_boxes", shulkers);
            row.put("availability", BlockPaletteCatalog.availabilityOf(blockId).name().toLowerCase());
            items.add(row);
        }

        int totalShulkersCeil = totalSlots == 0 ? 0 : (totalSlots + SLOTS_PER_SHULKER - 1) / SLOTS_PER_SHULKER;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scope", scopeLabel);
        out.put("total_items", totalItems);
        out.put("unique_materials", items.size());
        out.put("total_inventory_slots", totalSlots);
        out.put("total_shulker_boxes_needed", totalShulkersCeil);
        out.put("materials", items);
        return out;
    }

    private static String findNearestWallFallback(BlockEntry base) {
        String[] wallCandidates = {
                "minecraft:diorite", "minecraft:andesite", "minecraft:cobblestone",
                "minecraft:stone_bricks", "minecraft:sandstone", "minecraft:deepslate_bricks",
                "minecraft:blackstone", "minecraft:bricks", "minecraft:mud_bricks",
                "minecraft:tuff_bricks", "minecraft:prismarine", "minecraft:end_stone_bricks"
        };
        String bestWall = null;
        double bestDist = Double.MAX_VALUE;
        for (String id : wallCandidates) {
            BlockEntry entry = BlockPaletteCatalog.findBlock(id).orElse(null);
            BlockFamily fam = BlockPaletteCatalog.findFamilyForBlockOrName(id).orElse(null);
            if (entry == null || fam == null || !fam.variants().containsKey("wall")) {
                continue;
            }
            double dist = base.oklab().distanceTo(entry.oklab());
            if (dist < bestDist) {
                bestDist = dist;
                bestWall = fam.variants().get("wall");
            }
        }
        return bestWall;
    }
}
