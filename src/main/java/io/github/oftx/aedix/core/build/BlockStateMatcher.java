package io.github.oftx.aedix.core.build;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java block state normalization and equivalence helper used when comparing
 * target blueprint block states against live world block states.
 */
public final class BlockStateMatcher {

    private static final Set<String> AIR_IDS = Set.of(
            "minecraft:air",
            "minecraft:cave_air"
    );

    private BlockStateMatcher() {
    }

    /**
     * Returns true for normal air and cave air (never void_air, which indicates an unloaded chunk).
     */
    public static boolean isAirState(String blockState) {
        if (blockState == null || blockState.isBlank()) {
            return false;
        }
        return AIR_IDS.contains(blockId(blockState));
    }

    public static String blockId(String blockState) {
        if (blockState == null) {
            return "";
        }
        String trimmed = blockState.trim();
        int bracket = trimmed.indexOf('[');
        String id = bracket >= 0 ? trimmed.substring(0, bracket) : trimmed;
        if (!id.isEmpty() && !id.contains(":")) {
            return "minecraft:" + id;
        }
        return id;
    }

    public static Map<String, String> parseProperties(String blockState) {
        if (blockState == null) {
            return Collections.emptyMap();
        }
        int start = blockState.indexOf('[');
        int end = blockState.lastIndexOf(']');
        if (start < 0 || end <= start + 1) {
            return Collections.emptyMap();
        }
        String body = blockState.substring(start + 1, end).trim();
        if (body.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> props = new HashMap<>();
        String[] pairs = body.split(",");
        for (String pair : pairs) {
            int eq = pair.indexOf('=');
            if (eq > 0 && eq < pair.length() - 1) {
                props.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
            }
        }
        return props;
    }

    /**
     * Property-order-independent fallback equivalence check used in headless/test environments
     * where Minecraft's live {@code BlockStateParser} registry is unavailable.
     */
    public static boolean matchesNormalized(String currentWorldState, String targetState) {
        if (currentWorldState == null || targetState == null) {
            return false;
        }
        if (currentWorldState.equals(targetState)) {
            return true;
        }
        String curId = blockId(currentWorldState);
        String tgtId = blockId(targetState);
        if (AIR_IDS.contains(tgtId) && AIR_IDS.contains(curId)) {
            return true;
        }
        if (!curId.equals(tgtId)) {
            return false;
        }
        Map<String, String> curProps = parseProperties(currentWorldState);
        Map<String, String> tgtProps = parseProperties(targetState);
        if (curProps.equals(tgtProps)) {
            return true;
        }
        // If target specifies a subset of properties and world has full serialized properties,
        // verify every target property matches and ignore auto-computed leaf distance.
        if (!tgtProps.isEmpty() && curProps.size() >= tgtProps.size()) {
            for (Map.Entry<String, String> e : tgtProps.entrySet()) {
                if (!e.getValue().equals(curProps.get(e.getKey()))) {
                    return false;
                }
            }
            for (String extraKey : curProps.keySet()) {
                if (!tgtProps.containsKey(extraKey) && !"distance".equals(extraKey)) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }
}
