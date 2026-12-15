package io.github.oftx.aedix.core.geometry;

import io.github.oftx.aedix.core.terrain.BlockClassifier;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/**
 * Pure-Java parser, serializer, and directional transformer for Minecraft block state strings
 * such as {@code minecraft:oak_stairs[facing=north,half=bottom,shape=straight]}.
 */
public final class BlockStateUtil {

    public record ParsedState(String blockId, Map<String, String> properties) {
        public String prop(String key, String fallback) {
            return properties.getOrDefault(key, fallback);
        }

        public ParsedState with(String key, String value) {
            TreeMap<String, String> next = new TreeMap<>(properties);
            if (value == null) {
                next.remove(key);
            } else {
                next.put(key, value);
            }
            return new ParsedState(blockId, Collections.unmodifiableMap(next));
        }

        public String serialize() {
            if (properties.isEmpty()) {
                return blockId;
            }
            StringBuilder sb = new StringBuilder(blockId).append('[');
            boolean first = true;
            for (Map.Entry<String, String> e : properties.entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append(e.getKey()).append('=').append(e.getValue());
            }
            sb.append(']');
            return sb.toString();
        }
    }

    private BlockStateUtil() {
    }

    public static ParsedState parse(String stateString) {
        if (stateString == null || stateString.isBlank()) {
            return new ParsedState("minecraft:air", Map.of());
        }
        String trimmed = stateString.trim();
        int bracket = trimmed.indexOf('[');
        if (bracket < 0) {
            return new ParsedState(trimmed, Map.of());
        }
        String id = trimmed.substring(0, bracket);
        int end = trimmed.lastIndexOf(']');
        if (end <= bracket + 1) {
            return new ParsedState(id, Map.of());
        }
        TreeMap<String, String> props = new TreeMap<>();
        String body = trimmed.substring(bracket + 1, end);
        for (String part : body.split(",")) {
            int eq = part.indexOf('=');
            if (eq > 0 && eq < part.length() - 1) {
                props.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
            }
        }
        return new ParsedState(id, Collections.unmodifiableMap(props));
    }

    public static String baseId(String stateString) {
        if (stateString == null || stateString.isBlank()) {
            return "minecraft:air";
        }
        int bracket = stateString.indexOf('[');
        return (bracket < 0 ? stateString : stateString.substring(0, bracket)).trim();
    }

    public static String pathOf(String stateString) {
        String id = baseId(stateString);
        int colon = id.indexOf(':');
        return colon >= 0 ? id.substring(colon + 1) : id;
    }

    public static boolean isAir(String stateString) {
        return BlockClassifier.isAir(baseId(stateString));
    }

    public static boolean isStairs(String stateString) {
        return pathOf(stateString).endsWith("_stairs");
    }

    public static boolean isSlab(String stateString) {
        return pathOf(stateString).endsWith("_slab");
    }

    public static boolean isDoubleSlab(String stateString) {
        return isSlab(stateString) && "double".equals(parse(stateString).prop("type", "bottom"));
    }

    public static boolean isWall(String stateString) {
        return pathOf(stateString).endsWith("_wall");
    }

    public static boolean isFence(String stateString) {
        String p = pathOf(stateString);
        return p.endsWith("_fence") && !p.endsWith("_fence_gate");
    }

    public static boolean isFenceGate(String stateString) {
        return pathOf(stateString).endsWith("_fence_gate");
    }

    public static boolean isPaneOrBars(String stateString) {
        String p = pathOf(stateString);
        return p.endsWith("_pane") || p.equals("iron_bars") || p.endsWith("_bars");
    }

    public static boolean isDoor(String stateString) {
        String p = pathOf(stateString);
        return p.endsWith("_door") && !p.endsWith("_trapdoor");
    }

    public static boolean isTrapdoor(String stateString) {
        return pathOf(stateString).endsWith("_trapdoor");
    }

    public static boolean isGlass(String stateString) {
        String p = pathOf(stateString);
        return p.equals("glass") || p.endsWith("_glass");
    }

    /**
     * Returns true if a block acts as a passable space for player movement/headroom checks.
     */
    public static boolean isPassable(String stateString) {
        if (stateString == null || stateString.isBlank()) {
            return true;
        }
        String id = baseId(stateString);
        if (BlockClassifier.isAir(id) || BlockClassifier.isVegetationOrClutter(id)) {
            return true;
        }
        String p = pathOf(id);
        return p.endsWith("_torch")
                || p.equals("torch")
                || p.equals("soul_torch")
                || p.equals("redstone_torch")
                || p.endsWith("_carpet")
                || p.endsWith("_sign")
                || p.endsWith("_button")
                || p.endsWith("_pressure_plate")
                || p.equals("ladder")
                || p.equals("rail")
                || p.endsWith("_rail")
                || p.equals("lever")
                || p.equals("lantern")
                || p.equals("soul_lantern")
                || p.endsWith("_banner")
                || isDoor(id);
    }

    public static boolean isDoubleChestCapable(String stateString) {
        String p = pathOf(stateString);
        return p.equals("chest") || p.equals("trapped_chest");
    }

    /**
     * Returns true if a block is a full solid cube (for wall/fence/pane auto-connect and support checks).
     */
    public static boolean isFullSolid(String stateString) {
        if (stateString == null || stateString.isBlank()) {
            return false;
        }
        String id = baseId(stateString);
        if (BlockClassifier.isAir(id) || BlockClassifier.isWater(id) || BlockClassifier.isVegetationOrClutter(id)) {
            return false;
        }
        if (isPassable(stateString) || isStairs(stateString) || isWall(stateString)
                || isFence(stateString) || isFenceGate(stateString) || isPaneOrBars(stateString)
                || isTrapdoor(stateString) || isGlass(stateString)) {
            return false;
        }
        if (isSlab(stateString)) {
            return isDoubleSlab(stateString);
        }
        String p = pathOf(id);
        return !p.equals("chest")
                && !p.equals("trapped_chest")
                && !p.equals("ender_chest")
                && !p.endsWith("_bed")
                && !p.equals("enchanting_table")
                && !p.equals("anvil")
                && !p.equals("bell")
                && !p.equals("campfire")
                && !p.equals("soul_campfire")
                && !p.equals("chain")
                && !p.equals("iron_chain")
                && !p.equals("end_rod")
                && !p.equals("flower_pot")
                && !p.endsWith("_candle")
                && !p.equals("candle");
    }

    /**
     * Rotates directional block state properties clockwise by {@code steps90 * 90} degrees around the Y axis.
     */
    public static String rotateY(String stateString, int steps90) {
        int steps = Math.floorMod(steps90, 4);
        if (steps == 0) {
            return stateString;
        }
        ParsedState parsed = parse(stateString);
        if (parsed.properties().isEmpty()) {
            return stateString;
        }
        TreeMap<String, String> out = new TreeMap<>(parsed.properties());

        if (out.containsKey("facing")) {
            out.put("facing", rotateCardinal(out.get("facing"), steps));
        }
        if (out.containsKey("axis") && (steps % 2 == 1)) {
            String axis = out.get("axis");
            if ("x".equals(axis)) {
                out.put("axis", "z");
            } else if ("z".equals(axis)) {
                out.put("axis", "x");
            }
        }
        if (out.containsKey("rotation")) {
            try {
                int rot = Integer.parseInt(out.get("rotation"));
                out.put("rotation", String.valueOf(Math.floorMod(rot + steps * 4, 16)));
            } catch (NumberFormatException ignored) {
            }
        }
        rotateHorizontalBooleans(out, steps);
        return new ParsedState(parsed.blockId(), out).serialize();
    }

    /**
     * Mirrors directional block state properties across the X axis (flips east/west)
     * or the Z axis (flips north/south).
     */
    public static String mirror(String stateString, String mirrorAxis) {
        if (mirrorAxis == null || mirrorAxis.equalsIgnoreCase("none") || mirrorAxis.isBlank()) {
            return stateString;
        }
        boolean flipX = mirrorAxis.equalsIgnoreCase("x");
        boolean flipZ = mirrorAxis.equalsIgnoreCase("z");
        if (!flipX && !flipZ) {
            return stateString;
        }
        ParsedState parsed = parse(stateString);
        if (parsed.properties().isEmpty()) {
            return stateString;
        }
        TreeMap<String, String> out = new TreeMap<>(parsed.properties());

        if (out.containsKey("facing")) {
            String f = out.get("facing");
            if (flipX) {
                if ("east".equals(f)) out.put("facing", "west");
                else if ("west".equals(f)) out.put("facing", "east");
            } else {
                if ("north".equals(f)) out.put("facing", "south");
                else if ("south".equals(f)) out.put("facing", "north");
            }
        }
        if (out.containsKey("hinge")) {
            String h = out.get("hinge");
            if ("left".equals(h)) out.put("hinge", "right");
            else if ("right".equals(h)) out.put("hinge", "left");
        }
        if (isDoubleChestCapable(stateString) && out.containsKey("type")) {
            String t = out.get("type");
            if ("left".equals(t)) out.put("type", "right");
            else if ("right".equals(t)) out.put("type", "left");
        }
        if (out.containsKey("shape")) {
            String s = out.get("shape");
            out.put("shape", switch (s) {
                case "inner_left" -> "inner_right";
                case "inner_right" -> "inner_left";
                case "outer_left" -> "outer_right";
                case "outer_right" -> "outer_left";
                default -> s;
            });
        }
        if (flipX && (out.containsKey("east") || out.containsKey("west"))) {
            String e = out.get("east");
            String w = out.get("west");
            if (e != null) out.put("west", e); else out.remove("west");
            if (w != null) out.put("east", w); else out.remove("east");
        }
        if (flipZ && (out.containsKey("north") || out.containsKey("south"))) {
            String n = out.get("north");
            String s = out.get("south");
            if (n != null) out.put("south", n); else out.remove("south");
            if (s != null) out.put("north", s); else out.remove("north");
        }
        return new ParsedState(parsed.blockId(), out).serialize();
    }

    public static String rotateCardinal(String dir, int stepsCw) {
        if (dir == null) {
            return null;
        }
        int idx = switch (dir) {
            case "north" -> 0;
            case "east" -> 1;
            case "south" -> 2;
            case "west" -> 3;
            default -> -1;
        };
        if (idx < 0) {
            return dir;
        }
        int next = Math.floorMod(idx + stepsCw, 4);
        return switch (next) {
            case 0 -> "north";
            case 1 -> "east";
            case 2 -> "south";
            default -> "west";
        };
    }

    private static void rotateHorizontalBooleans(TreeMap<String, String> out, int steps) {
        if (!out.containsKey("north") && !out.containsKey("east")
                && !out.containsKey("south") && !out.containsKey("west")) {
            return;
        }
        String n = out.get("north");
        String e = out.get("east");
        String s = out.get("south");
        String w = out.get("west");
        String[] vals = {n, e, s, w};
        String[] keys = {"north", "east", "south", "west"};
        for (int i = 0; i < 4; i++) {
            String v = vals[Math.floorMod(i - steps, 4)];
            if (v != null) {
                out.put(keys[i], v);
            } else {
                out.remove(keys[i]);
            }
        }
    }
}
