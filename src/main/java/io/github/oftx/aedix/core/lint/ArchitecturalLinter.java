package io.github.oftx.aedix.core.lint;

import io.github.oftx.aedix.core.geometry.BlockStateUtil;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.core.terrain.TerrainSnapshot;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Headless architectural rule linter checking structural support (floating blocks),
 * water-foundation warnings, doorway/stair headroom clearance, interior walkability reachability,
 * half-slab floating gaps, diagonal pane corner gaps, multiblock pairing (chests/doors/beds),
 * and live block ID validity.
 */
public final class ArchitecturalLinter {

    public enum Severity {
        ERROR,
        WARNING
    }

    public record LintIssue(
            String rule,
            Severity severity,
            BlockCoord coord,
            String message,
            String suggestion
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("rule", rule);
            m.put("severity", severity.name());
            m.put("coord", List.of(coord.x(), coord.y(), coord.z()));
            m.put("message", message);
            m.put("suggestion", suggestion);
            return m;
        }
    }

    public record LintReport(
            boolean passed,
            int errorCount,
            int warningCount,
            int checkedBlocks,
            List<LintIssue> issues
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("passed", passed);
            m.put("error_count", errorCount);
            m.put("warning_count", warningCount);
            m.put("checked_blocks", checkedBlocks);
            m.put("issues", issues.stream().map(LintIssue::toMap).toList());
            return m;
        }
    }

    private static final List<LintRule> PLUGGABLE_RULES = List.of(
            new TerrainFitRule(),
            new DoubleDoorHingeRule()
    );

    public static final Set<String> ALL_RULES = Set.of(
            "floating_support",
            "headroom",
            "reachability",
            "half_slab_gap",
            "pane_corner_gap",
            "multiblock_pairing",
            "block_id_validity",
            "terrain_fit",
            "double_door_hinge"
    );

    public static final Set<String> PREVIEW_RULES = Set.of(
            "half_slab_gap",
            "pane_corner_gap",
            "multiblock_pairing",
            "block_id_validity",
            "double_door_hinge"
    );

    private static final Map<String, String> RENAMED_LEGACY_BLOCKS = Map.of(
            "minecraft:chain", "minecraft:iron_chain",
            "minecraft:grass", "minecraft:short_grass"
    );

    private static final int[][] DIRS_6 = {
            {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}
    };
    private static final int[][] DIRS_4 = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1}
    };

    private ArchitecturalLinter() {
    }

    public static LintReport lint(
            Map<BlockCoord, String> sceneBlocks,
            RegionBox region,
            TerrainSnapshot terrain,
            Set<String> enabledRules,
            int maxIssues
    ) {
        BlockCoord origin = region != null ? region.min()
                : (terrain != null ? terrain.region().min() : new BlockCoord(0, 0, 0));
        return lint(sceneBlocks, region, origin, terrain, enabledRules, maxIssues, null);
    }

    public static LintReport lint(
            Map<BlockCoord, String> sceneBlocks,
            RegionBox region,
            BlockCoord worldOrigin,
            TerrainSnapshot terrain,
            Set<String> enabledRules,
            int maxIssues
    ) {
        return lint(sceneBlocks, region, worldOrigin, terrain, enabledRules, maxIssues, null);
    }

    public static LintReport lint(
            Map<BlockCoord, String> sceneBlocks,
            RegionBox region,
            BlockCoord worldOrigin,
            TerrainSnapshot terrain,
            Set<String> enabledRules,
            int maxIssues,
            Predicate<String> knownBlockIdCheck
    ) {
        BlockCoord origin = worldOrigin != null ? worldOrigin
                : (region != null ? region.min() : new BlockCoord(0, 0, 0));
        int cap = Math.max(1, Math.min(200, maxIssues));
        Set<String> rules = (enabledRules == null || enabledRules.isEmpty())
                ? ALL_RULES
                : enabledRules;

        Map<BlockCoord, String> solidBlocks = new HashMap<>();
        for (Map.Entry<BlockCoord, String> e : sceneBlocks.entrySet()) {
            if (e.getValue() != null && !BlockStateUtil.isAir(e.getValue())) {
                solidBlocks.put(e.getKey(), e.getValue());
            }
        }

        List<LintIssue> issues = new ArrayList<>();
        if (solidBlocks.isEmpty()) {
            return new LintReport(true, 0, 0, 0, List.of());
        }

        if (rules.contains("floating_support")) {
            checkFloatingSupport(solidBlocks, origin, terrain, issues, cap);
        }
        if (rules.contains("headroom") && issues.size() < cap) {
            checkHeadroom(solidBlocks, region, issues, cap);
        }
        if (rules.contains("reachability") && issues.size() < cap) {
            checkReachability(solidBlocks, region, issues, cap);
        }
        if (rules.contains("half_slab_gap") && issues.size() < cap) {
            checkHalfSlabGaps(solidBlocks, issues, cap);
        }
        if (rules.contains("pane_corner_gap") && issues.size() < cap) {
            checkPaneCornerGaps(solidBlocks, issues, cap);
        }
        if (rules.contains("multiblock_pairing") && issues.size() < cap) {
            checkMultiblockPairing(solidBlocks, issues, cap);
        }
        if (rules.contains("block_id_validity") && issues.size() < cap) {
            checkBlockIdValidity(solidBlocks, knownBlockIdCheck, issues, cap);
        }

        LintRule.LintContext ctx = new LintRule.LintContext(solidBlocks, region, origin, terrain, knownBlockIdCheck);
        for (LintRule rule : PLUGGABLE_RULES) {
            if (issues.size() >= cap) {
                break;
            }
            if (rules.contains(rule.id())) {
                rule.check(ctx, issues, cap);
            }
        }

        int errors = 0;
        int warnings = 0;
        for (LintIssue i : issues) {
            if (i.severity() == Severity.ERROR) errors++;
            else warnings++;
        }
        return new LintReport(errors == 0, errors, warnings, solidBlocks.size(), List.copyOf(issues));
    }

    /**
     * Runs the fast local geometric & block-ID checks suitable for automatic feedback during
     * {@code preview_voxel_ops} before committing or applying to the world.
     */
    public static List<String> quickPreviewWarnings(
            Map<BlockCoord, String> sceneBlocks,
            Predicate<String> knownBlockIdCheck,
            int maxIssues
    ) {
        LintReport report = lint(sceneBlocks, null, null, null, PREVIEW_RULES, maxIssues, knownBlockIdCheck);
        if (report.issues().isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>(report.issues().size());
        for (LintIssue issue : report.issues()) {
            out.add("[" + issue.rule() + "] " + issue.message() + " Suggestion: " + issue.suggestion());
        }
        return List.copyOf(out);
    }

    private static void checkFloatingSupport(
            Map<BlockCoord, String> blocks,
            BlockCoord origin,
            TerrainSnapshot terrain,
            List<LintIssue> issues,
            int cap
    ) {
        // 1. Identify all grounded seed blocks
        Set<BlockCoord> grounded = new HashSet<>();
        Queue<BlockCoord> queue = new ArrayDeque<>();
        int waterFoundationCount = 0;
        BlockCoord sampleWaterCoord = null;

        for (BlockCoord c : blocks.keySet()) {
            if (isGrounded(c, origin, terrain)) {
                grounded.add(c);
                queue.add(c);
            }
            if (terrain != null) {
                int tx = origin.x() + c.x() - terrain.region().min().x();
                int tz = origin.z() + c.z() - terrain.region().min().z();
                if (tx >= 0 && tx < terrain.region().sizeX() && tz >= 0 && tz < terrain.region().sizeZ() && terrain.isWater(tx, tz)) {
                    int wg = terrain.groundY(tx, tz);
                    int localGroundY = wg == TerrainSnapshot.NO_GROUND ? Integer.MIN_VALUE : wg - origin.y();
                    if (c.y() <= localGroundY + 2) {
                        waterFoundationCount++;
                        if (sampleWaterCoord == null) {
                            sampleWaterCoord = c;
                        }
                    }
                }
            }
        }

        if (waterFoundationCount > 0 && sampleWaterCoord != null && issues.size() < cap) {
            issues.add(new LintIssue(
                    "floating_support",
                    Severity.WARNING,
                    sampleWaterCoord,
                    waterFoundationCount + " low-level structural block(s) sit directly over water.",
                    "Relocate the structure onto dry ground using geometry.transform_layer or build deliberate stilts/piers."
            ));
        }

        // 2. Flood-fill structural support across 6-connected placed blocks
        while (!queue.isEmpty()) {
            BlockCoord cur = queue.poll();
            for (int[] d : DIRS_6) {
                BlockCoord next = new BlockCoord(cur.x() + d[0], cur.y() + d[1], cur.z() + d[2]);
                if (blocks.containsKey(next) && grounded.add(next)) {
                    queue.add(next);
                }
            }
        }

        // 3. Group ungrounded blocks into connected floating components
        Set<BlockCoord> visitedFloating = new HashSet<>();
        for (BlockCoord start : blocks.keySet()) {
            if (grounded.contains(start) || !visitedFloating.add(start)) {
                continue;
            }
            List<BlockCoord> component = new ArrayList<>();
            Queue<BlockCoord> compQ = new ArrayDeque<>();
            compQ.add(start);
            BlockCoord lowest = start;

            while (!compQ.isEmpty()) {
                BlockCoord cur = compQ.poll();
                component.add(cur);
                if (cur.y() < lowest.y()) {
                    lowest = cur;
                }
                for (int[] d : DIRS_6) {
                    BlockCoord next = new BlockCoord(cur.x() + d[0], cur.y() + d[1], cur.z() + d[2]);
                    if (blocks.containsKey(next) && !grounded.contains(next) && visitedFloating.add(next)) {
                        compQ.add(next);
                    }
                }
            }

            if (issues.size() < cap) {
                issues.add(new LintIssue(
                        "floating_support",
                        Severity.ERROR,
                        lowest,
                        "Floating disconnected component of " + component.size()
                                + " block(s) has no ground support (lowest at " + lowest + ").",
                        "Extend foundation pillars down to groundY(x, z) or connect the component to a supported structure."
                ));
            }
        }
    }

    private static boolean isGrounded(BlockCoord local, BlockCoord origin, TerrainSnapshot terrain) {
        if (local.y() <= 0) {
            return true;
        }
        if (terrain != null) {
            int tx = origin.x() + local.x() - terrain.region().min().x();
            int tz = origin.z() + local.z() - terrain.region().min().z();
            if (tx >= 0 && tx < terrain.region().sizeX() && tz >= 0 && tz < terrain.region().sizeZ()) {
                int worldGroundY = terrain.groundY(tx, tz);
                if (worldGroundY != TerrainSnapshot.NO_GROUND) {
                    int localGroundY = worldGroundY - origin.y();
                    return local.y() <= localGroundY + 1;
                }
            }
        }
        return false;
    }

    private static void checkHeadroom(
            Map<BlockCoord, String> blocks,
            RegionBox region,
            List<LintIssue> issues,
            int cap
    ) {
        for (Map.Entry<BlockCoord, String> entry : blocks.entrySet()) {
            if (issues.size() >= cap) {
                return;
            }
            BlockCoord pos = entry.getKey();
            String state = entry.getValue();

            // Doorway headroom & upper-half check
            if (BlockStateUtil.isDoor(state)) {
                var parsed = BlockStateUtil.parse(state);
                if ("lower".equals(parsed.prop("half", "lower"))) {
                    BlockCoord upperPos = new BlockCoord(pos.x(), pos.y() + 1, pos.z());
                    String upper = blocks.get(upperPos);
                    if (upper != null && !BlockStateUtil.isDoor(upper) && !BlockStateUtil.isPassable(upper)) {
                        issues.add(new LintIssue(
                                "headroom",
                                Severity.ERROR,
                                upperPos,
                                "Door upper half at " + upperPos + " is obstructed by " + upper + ".",
                                "Clear the block above the door and run geometry.auto_connect to complete the door."
                        ));
                    }
                    String facing = parsed.prop("facing", "north");
                    checkDoorApproach(pos, facing, blocks, issues, cap);
                }
            }

            // Stair headroom check (bottom stairs need 2 passable cells above to walk smoothly)
            if (BlockStateUtil.isStairs(state)) {
                var parsed = BlockStateUtil.parse(state);
                if ("bottom".equals(parsed.prop("half", "bottom"))) {
                    BlockCoord above1 = new BlockCoord(pos.x(), pos.y() + 1, pos.z());
                    BlockCoord above2 = new BlockCoord(pos.x(), pos.y() + 2, pos.z());
                    String b1 = blocks.get(above1);
                    String b2 = blocks.get(above2);
                    // Only flag if there is an interior/walkable context (not a pitched roof stair on top of walls)
                    boolean hasFloorOrStairNeighbor = isWalkableStairContext(pos, blocks);
                    if (hasFloorOrStairNeighbor && b1 != null && !BlockStateUtil.isPassable(b1)) {
                        issues.add(new LintIssue(
                                "headroom",
                                Severity.WARNING,
                                above1,
                                "Stair at " + pos + " has obstructed clearance directly above (" + b1 + ").",
                                "Keep at least 2 blocks of clear headroom above walkable stairs."
                        ));
                    } else if (hasFloorOrStairNeighbor && b2 != null && !BlockStateUtil.isPassable(b2)
                            && !BlockStateUtil.isStairs(b2)) {
                        issues.add(new LintIssue(
                                "headroom",
                                Severity.WARNING,
                                above2,
                                "Stair at " + pos + " has tight ceiling clearance 2 blocks above (" + b2 + ").",
                                "Raise ceiling or open the stairwell above " + pos + " for comfortable player headroom."
                        ));
                    }
                }
            }
        }
    }

    private static void checkDoorApproach(
            BlockCoord doorPos,
            String facing,
            Map<BlockCoord, String> blocks,
            List<LintIssue> issues,
            int cap
    ) {
        int dx = "east".equals(facing) ? 1 : ("west".equals(facing) ? -1 : 0);
        int dz = "south".equals(facing) ? 1 : ("north".equals(facing) ? -1 : 0);
        for (int sign : new int[]{1, -1}) {
            if (issues.size() >= cap) return;
            BlockCoord feet = new BlockCoord(doorPos.x() + dx * sign, doorPos.y(), doorPos.z() + dz * sign);
            BlockCoord head = new BlockCoord(feet.x(), feet.y() + 1, feet.z());
            String fBlock = blocks.get(feet);
            String hBlock = blocks.get(head);
            boolean feetBlocked = fBlock != null && !BlockStateUtil.isPassable(fBlock) && !BlockStateUtil.isSlab(fBlock) && !BlockStateUtil.isStairs(fBlock);
            boolean headBlocked = hBlock != null && !BlockStateUtil.isPassable(hBlock);
            if (feetBlocked || headBlocked) {
                issues.add(new LintIssue(
                        "headroom",
                        Severity.ERROR,
                        feetBlocked ? feet : head,
                        "Doorway at " + doorPos + " is blocked immediately " + (sign == 1 ? "in front" : "behind")
                                + " at " + (feetBlocked ? feet : head) + ".",
                        "Clear a 2-block-high walkable space on both sides of the doorway."
                ));
            }
        }
    }

    private static boolean isWalkableStairContext(BlockCoord pos, Map<BlockCoord, String> blocks) {
        // Distinguish interior staircase from pitched roof: roof stairs usually sit with air beneath or another stair diagonally below
        BlockCoord below = new BlockCoord(pos.x(), pos.y() - 1, pos.z());
        if (blocks.containsKey(below) && BlockStateUtil.isFullSolid(blocks.get(below))) {
            // Check if adjacent lower or upper stair exists on same axis
            for (int[] d : DIRS_4) {
                BlockCoord stepDown = new BlockCoord(pos.x() + d[0], pos.y() - 1, pos.z() + d[1]);
                BlockCoord stepUp = new BlockCoord(pos.x() + d[0], pos.y() + 1, pos.z() + d[1]);
                String sd = blocks.get(stepDown);
                String su = blocks.get(stepUp);
                if ((sd != null && BlockStateUtil.isStairs(sd)) || (su != null && BlockStateUtil.isStairs(su))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void checkReachability(
            Map<BlockCoord, String> blocks,
            RegionBox region,
            List<LintIssue> issues,
            int cap
    ) {
        // Compute tight horizontal footprint of placed structure
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (BlockCoord c : blocks.keySet()) {
            minX = Math.min(minX, c.x());
            maxX = Math.max(maxX, c.x());
            minZ = Math.min(minZ, c.z());
            maxZ = Math.max(maxZ, c.z());
        }

        // Find all walkable standing positions (feet coordinate where y-1 is solid/stair/slab and y, y+1 are passable)
        Set<BlockCoord> walkable = new HashSet<>();
        List<BlockCoord> seeds = new ArrayList<>();

        for (Map.Entry<BlockCoord, String> entry : blocks.entrySet()) {
            BlockCoord floor = entry.getKey();
            String floorState = entry.getValue();
            if (!BlockStateUtil.isFullSolid(floorState) && !BlockStateUtil.isSlab(floorState) && !BlockStateUtil.isStairs(floorState)) {
                continue;
            }
            BlockCoord feet = new BlockCoord(floor.x(), floor.y() + 1, floor.z());
            BlockCoord head = new BlockCoord(floor.x(), floor.y() + 2, floor.z());
            if (isCellPassable(blocks.get(feet)) && isCellPassable(blocks.get(head))) {
                walkable.add(feet);
                if (BlockStateUtil.isDoor(blocks.get(feet))) {
                    seeds.add(feet);
                }
            }
        }

        if (walkable.isEmpty()) {
            return;
        }

        // If no doors found, seed from walkable tiles on the outer perimeter of the structure
        if (seeds.isEmpty()) {
            for (BlockCoord w : walkable) {
                if (w.x() == minX || w.x() == maxX || w.z() == minZ || w.z() == maxZ) {
                    seeds.add(w);
                }
            }
        }
        if (seeds.isEmpty()) {
            seeds.add(walkable.iterator().next());
        }

        // BFS player walkability (level step, step up +1, step down -1 or -2)
        Set<BlockCoord> reached = new HashSet<>(seeds);
        Queue<BlockCoord> queue = new ArrayDeque<>(seeds);
        while (!queue.isEmpty()) {
            BlockCoord cur = queue.poll();
            for (int[] d : DIRS_4) {
                for (int dy : new int[]{0, 1, -1, -2}) {
                    BlockCoord next = new BlockCoord(cur.x() + d[0], cur.y() + dy, cur.z() + d[1]);
                    if (walkable.contains(next) && reached.add(next)) {
                        queue.add(next);
                    }
                }
            }
        }

        // Report unreachable interior pockets (ignore exterior roof tiles above highest wall/floor)
        Set<BlockCoord> unreachedInterior = new HashSet<>();
        for (BlockCoord w : walkable) {
            if (!reached.contains(w) && isLikelyInterior(w, blocks, minX, maxX, minZ, maxZ)) {
                unreachedInterior.add(w);
            }
        }

        if (!unreachedInterior.isEmpty() && issues.size() < cap) {
            BlockCoord sample = unreachedInterior.iterator().next();
            issues.add(new LintIssue(
                    "reachability",
                    Severity.WARNING,
                    sample,
                    unreachedInterior.size() + " walkable interior floor tile(s) are unreachable from the entrance (e.g. " + sample + ").",
                    "Add a doorway, archway, or staircase connecting the isolated room to the main entrance."
            ));
        }
    }

    private static boolean isCellPassable(String state) {
        return state == null || BlockStateUtil.isPassable(state);
    }

    private static boolean isLikelyInterior(BlockCoord feet, Map<BlockCoord, String> blocks, int minX, int maxX, int minZ, int maxZ) {
        if (feet.x() <= minX || feet.x() >= maxX || feet.z() <= minZ || feet.z() >= maxZ) {
            return false;
        }
        // Check if there is a roof/ceiling somewhere above this walkable cell
        for (int dy = 2; dy <= 12; dy++) {
            String above = blocks.get(new BlockCoord(feet.x(), feet.y() + dy, feet.z()));
            if (above != null && !BlockStateUtil.isAir(above)) {
                return true;
            }
        }
        return false;
    }

    private static void checkHalfSlabGaps(
            Map<BlockCoord, String> blocks,
            List<LintIssue> issues,
            int cap
    ) {
        for (Map.Entry<BlockCoord, String> entry : blocks.entrySet()) {
            if (issues.size() >= cap) {
                return;
            }
            BlockCoord pos = entry.getKey();
            String state = entry.getValue();

            if (BlockStateUtil.isSlab(state)) {
                String slabType = BlockStateUtil.parse(state).prop("type", "bottom");
                if ("bottom".equals(slabType)) {
                    BlockCoord above = new BlockCoord(pos.x(), pos.y() + 1, pos.z());
                    String aboveState = blocks.get(above);
                    if (aboveState != null && !BlockStateUtil.isAir(aboveState)) {
                        issues.add(new LintIssue(
                                "half_slab_gap",
                                Severity.WARNING,
                                above,
                                "Block " + aboveState + " at " + above + " rests above a bottom half-slab (" + state + "), leaving a 0.5-block floating gap.",
                                "Replace the bottom slab at " + pos + " with a full block or double slab, or lower " + aboveState + " onto a full block."
                        ));
                    }
                }
            }

            if (isCeilingHangingBlock(state) && issues.size() < cap) {
                BlockCoord above = new BlockCoord(pos.x(), pos.y() + 1, pos.z());
                String aboveState = blocks.get(above);
                if (aboveState != null && BlockStateUtil.isSlab(aboveState)
                        && "top".equals(BlockStateUtil.parse(aboveState).prop("type", "bottom"))) {
                    issues.add(new LintIssue(
                            "half_slab_gap",
                            Severity.WARNING,
                            pos,
                            "Hanging block " + state + " at " + pos + " is directly below a top half-slab (" + aboveState + "), leaving a 0.5-block floating gap.",
                            "Replace the top slab at " + above + " with a full block or double slab so the hanging attachment meets flush."
                    ));
                }
            }
        }
    }

    private static boolean isCeilingHangingBlock(String state) {
        var parsed = BlockStateUtil.parse(state);
        String path = BlockStateUtil.pathOf(parsed.blockId());
        if (path.equals("lantern") || path.equals("soul_lantern")) {
            return "true".equals(parsed.prop("hanging", "false"));
        }
        if (path.equals("bell")) {
            return "ceiling".equals(parsed.prop("attachment", "floor"));
        }
        return path.endsWith("_hanging_sign") && !path.endsWith("_wall_hanging_sign");
    }

    private static void checkPaneCornerGaps(
            Map<BlockCoord, String> blocks,
            List<LintIssue> issues,
            int cap
    ) {
        for (Map.Entry<BlockCoord, String> entry : blocks.entrySet()) {
            if (issues.size() >= cap) {
                return;
            }
            BlockCoord pos = entry.getKey();
            String state = entry.getValue();
            if (!BlockStateUtil.isPaneOrBars(state)) {
                continue;
            }

            for (int[] d : DIRS_4) {
                if (issues.size() >= cap) {
                    return;
                }
                BlockCoord openSide = new BlockCoord(pos.x() + d[0], pos.y(), pos.z() + d[1]);
                BlockCoord oppSide = new BlockCoord(pos.x() - d[0], pos.y(), pos.z() - d[1]);
                if (blocks.containsKey(openSide) || !blocks.containsKey(oppSide)) {
                    continue;
                }
                int px = -d[1];
                int pz = d[0];
                boolean diagonalCornerGap = false;
                for (int sign : new int[]{1, -1}) {
                    BlockCoord perp = new BlockCoord(pos.x() + px * sign, pos.y(), pos.z() + pz * sign);
                    BlockCoord diag = new BlockCoord(pos.x() + d[0] + px * sign, pos.y(), pos.z() + d[1] + pz * sign);
                    String diagState = blocks.get(diag);
                    if (!blocks.containsKey(perp) && diagState != null && BlockStateUtil.isFullSolid(diagState)) {
                        diagonalCornerGap = true;
                        break;
                    }
                }
                if (diagonalCornerGap) {
                    issues.add(new LintIssue(
                            "pane_corner_gap",
                            Severity.WARNING,
                            pos,
                            "Thin pane/bars " + state + " at " + pos + " terminates beside a diagonal wall corner, leaving an open draft gap.",
                            "Frame the outer window edge with a solid wall block or use full glass blocks on curved/diagonal walls."
                    ));
                    break;
                }
            }
        }
    }

    private static void checkMultiblockPairing(
            Map<BlockCoord, String> blocks,
            List<LintIssue> issues,
            int cap
    ) {
        for (Map.Entry<BlockCoord, String> entry : blocks.entrySet()) {
            if (issues.size() >= cap) {
                return;
            }
            BlockCoord pos = entry.getKey();
            String state = entry.getValue();
            var parsed = BlockStateUtil.parse(state);
            String path = BlockStateUtil.pathOf(parsed.blockId());

            if (path.equals("chest") || path.equals("trapped_chest")) {
                String type = parsed.prop("type", "single");
                if ("left".equals(type) || "right".equals(type)) {
                    String facing = parsed.prop("facing", "north");
                    int[] f = facingVec(facing);
                    int rx = -f[1];
                    int rz = f[0];
                    int dir = "left".equals(type) ? 1 : -1;
                    String expectedPartnerType = "left".equals(type) ? "right" : "left";
                    BlockCoord partnerPos = new BlockCoord(pos.x() + rx * dir, pos.y(), pos.z() + rz * dir);
                    String partnerState = blocks.get(partnerPos);
                    boolean validPartner = false;
                    if (partnerState != null) {
                        var pp = BlockStateUtil.parse(partnerState);
                        validPartner = parsed.blockId().equals(pp.blockId())
                                && facing.equals(pp.prop("facing", "north"))
                                && expectedPartnerType.equals(pp.prop("type", "single"));
                    }
                    if (!validPartner) {
                        BlockCoord oppositePos = new BlockCoord(pos.x() - rx * dir, pos.y(), pos.z() - rz * dir);
                        String oppState = blocks.get(oppositePos);
                        boolean swapped = oppState != null
                                && parsed.blockId().equals(BlockStateUtil.baseId(oppState))
                                && expectedPartnerType.equals(BlockStateUtil.parse(oppState).prop("type", "single"));
                        issues.add(new LintIssue(
                                "multiblock_pairing",
                                Severity.WARNING,
                                pos,
                                swapped
                                        ? "Double chest " + state + " at " + pos + " has left/right halves swapped relative to facing=" + facing + "."
                                        : "Double chest half " + state + " at " + pos + " is missing its " + expectedPartnerType + " partner at " + partnerPos + ".",
                                swapped
                                        ? "Swap type=left and type=right on the two adjacent chest blocks so their latches join in the center."
                                        : "Place a matching " + parsed.blockId() + "[facing=" + facing + ",type=" + expectedPartnerType + "] at " + partnerPos + " or set type=single."
                        ));
                    }
                }
            }

            if (BlockStateUtil.isDoor(state) && issues.size() < cap) {
                String half = parsed.prop("half", "lower");
                BlockCoord partnerPos = new BlockCoord(pos.x(), pos.y() + ("lower".equals(half) ? 1 : -1), pos.z());
                String expectedHalf = "lower".equals(half) ? "upper" : "lower";
                String partnerState = blocks.get(partnerPos);
                boolean ok = partnerState != null
                        && parsed.blockId().equals(BlockStateUtil.baseId(partnerState))
                        && expectedHalf.equals(BlockStateUtil.parse(partnerState).prop("half", "lower"));
                if (!ok) {
                    issues.add(new LintIssue(
                            "multiblock_pairing",
                            Severity.WARNING,
                            pos,
                            "Door " + half + " half " + state + " at " + pos + " is missing its matching " + expectedHalf + " half at " + partnerPos + ".",
                            "Place " + parsed.blockId() + "[half=" + expectedHalf + "] at " + partnerPos + " (or run geometry.auto_connect)."
                    ));
                }
            }

            if (path.endsWith("_bed") && issues.size() < cap) {
                String part = parsed.prop("part", "foot");
                String facing = parsed.prop("facing", "north");
                int[] f = facingVec(facing);
                int dir = "foot".equals(part) ? 1 : -1;
                String expectedPart = "foot".equals(part) ? "head" : "foot";
                BlockCoord partnerPos = new BlockCoord(pos.x() + f[0] * dir, pos.y(), pos.z() + f[1] * dir);
                String partnerState = blocks.get(partnerPos);
                boolean ok = partnerState != null
                        && parsed.blockId().equals(BlockStateUtil.baseId(partnerState))
                        && facing.equals(BlockStateUtil.parse(partnerState).prop("facing", "north"))
                        && expectedPart.equals(BlockStateUtil.parse(partnerState).prop("part", "foot"));
                if (!ok) {
                    issues.add(new LintIssue(
                            "multiblock_pairing",
                            Severity.WARNING,
                            pos,
                            "Bed " + part + " " + state + " at " + pos + " is missing its matching " + expectedPart + " at " + partnerPos + ".",
                            "Place " + parsed.blockId() + "[facing=" + facing + ",part=" + expectedPart + "] at " + partnerPos + "."
                    ));
                }
            }
        }
    }

    private static int[] facingVec(String facing) {
        return switch (facing) {
            case "east" -> new int[]{1, 0};
            case "west" -> new int[]{-1, 0};
            case "south" -> new int[]{0, 1};
            default -> new int[]{0, -1};
        };
    }

    private static void checkBlockIdValidity(
            Map<BlockCoord, String> blocks,
            Predicate<String> knownBlockIdCheck,
            List<LintIssue> issues,
            int cap
    ) {
        Set<String> reportedIds = new HashSet<>();
        for (Map.Entry<BlockCoord, String> entry : blocks.entrySet()) {
            if (issues.size() >= cap) {
                return;
            }
            String baseId = BlockStateUtil.baseId(entry.getValue());
            if (reportedIds.contains(baseId)) {
                continue;
            }
            String replacement = RENAMED_LEGACY_BLOCKS.get(baseId);
            if (replacement != null) {
                reportedIds.add(baseId);
                issues.add(new LintIssue(
                        "block_id_validity",
                        Severity.ERROR,
                        entry.getKey(),
                        "Legacy/renamed block ID '" + baseId + "' at " + entry.getKey() + " is invalid in Minecraft 26.3.",
                        "Use '" + replacement + "' instead."
                ));
                continue;
            }
            if (knownBlockIdCheck != null && !knownBlockIdCheck.test(baseId)) {
                reportedIds.add(baseId);
                issues.add(new LintIssue(
                        "block_id_validity",
                        Severity.ERROR,
                        entry.getKey(),
                        "Unknown Minecraft block ID '" + baseId + "' at " + entry.getKey() + " is not registered in this Minecraft version.",
                        "Verify the exact namespaced block ID (use palette.family or scan_world_blocks for valid IDs)."
                ));
            }
        }
    }
}
