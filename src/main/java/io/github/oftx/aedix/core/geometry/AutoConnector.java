package io.github.oftx.aedix.core.geometry;

import io.github.oftx.aedix.core.geometry.BlockStateUtil.ParsedState;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Automatically updates connectable block states (stairs corner shapes, fences, walls,
 * glass panes / iron bars, double-tall doors, and double chests) based on neighboring
 * blocks in the scene and optional live-world context.
 */
public final class AutoConnector {

    public record AutoConnectResult(
            Map<BlockCoord, String> updatedLayerBlocks,
            int stairsUpdated,
            int fencesUpdated,
            int wallsUpdated,
            int panesUpdated,
            int doorsCompleted,
            int chestsUpdated
    ) {
        public AutoConnectResult(
                Map<BlockCoord, String> updatedLayerBlocks,
                int stairsUpdated,
                int fencesUpdated,
                int wallsUpdated,
                int panesUpdated,
                int doorsCompleted
        ) {
            this(updatedLayerBlocks, stairsUpdated, fencesUpdated, wallsUpdated, panesUpdated, doorsCompleted, 0);
        }

        public int totalUpdated() {
            return stairsUpdated + fencesUpdated + wallsUpdated + panesUpdated + doorsCompleted + chestsUpdated;
        }
    }

    private AutoConnector() {
    }

    /**
     * Collects the 6-neighbor local coordinates surrounding connectable blocks in {@code targetLayerBlocks}
     * that are not already present in {@code targetLayerBlocks} or {@code fullSceneContext}.
     * Used to minimally sample adjacent live-world blocks for incremental renovation.
     */
    public static Set<BlockCoord> collectWorldNeighborCoords(
            Map<BlockCoord, String> targetLayerBlocks,
            Map<BlockCoord, String> fullSceneContext
    ) {
        return collectNeighborShell(targetLayerBlocks, fullSceneContext, true);
    }

    /**
     * Collects the 6-neighbor local coordinates surrounding ALL blocks in {@code targetLayerBlocks}
     * (including solid blocks and explicit air) that are not already present in {@code targetLayerBlocks}
     * or {@code fullSceneContext}. Used for bidirectional live-world neighbor updates so existing
     * world fences/walls/panes/stairs adjacent to newly placed solid blocks or cleared air also update.
     */
    public static Set<BlockCoord> collectBoundaryWorldNeighborCoords(
            Map<BlockCoord, String> targetLayerBlocks,
            Map<BlockCoord, String> fullSceneContext
    ) {
        return collectNeighborShell(targetLayerBlocks, fullSceneContext, false);
    }

    private static Set<BlockCoord> collectNeighborShell(
            Map<BlockCoord, String> targetLayerBlocks,
            Map<BlockCoord, String> fullSceneContext,
            boolean connectableOnly
    ) {
        if (targetLayerBlocks == null || targetLayerBlocks.isEmpty()) {
            return Set.of();
        }
        Set<BlockCoord> needed = new LinkedHashSet<>();
        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (Map.Entry<BlockCoord, String> entry : targetLayerBlocks.entrySet()) {
            if (connectableOnly && !isConnectableBlock(entry.getValue())) {
                continue;
            }
            BlockCoord pos = entry.getKey();
            for (int[] d : dirs) {
                BlockCoord neighbor = new BlockCoord(pos.x() + d[0], pos.y() + d[1], pos.z() + d[2]);
                if (!targetLayerBlocks.containsKey(neighbor)
                        && (fullSceneContext == null || !fullSceneContext.containsKey(neighbor))) {
                    needed.add(neighbor);
                }
            }
        }
        return needed;
    }

    public static boolean isConnectableBlock(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        return BlockStateUtil.isStairs(raw)
                || BlockStateUtil.isFence(raw)
                || BlockStateUtil.isPaneOrBars(raw)
                || BlockStateUtil.isWall(raw)
                || BlockStateUtil.isDoor(raw)
                || BlockStateUtil.isDoubleChestCapable(raw);
    }

    /**
     * Returns true if an existing live-world block of this type can change its connection
     * properties when an adjacent block is added, changed, or cleared.
     */
    public static boolean isBidirectionalWorldConnectable(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        return BlockStateUtil.isStairs(raw)
                || BlockStateUtil.isFence(raw)
                || BlockStateUtil.isPaneOrBars(raw)
                || BlockStateUtil.isWall(raw)
                || BlockStateUtil.isDoubleChestCapable(raw);
    }

    public static AutoConnectResult connect(
            Map<BlockCoord, String> targetLayerBlocks,
            Map<BlockCoord, String> fullSceneContext,
            RegionBox selectionRegion
    ) {
        return connect(targetLayerBlocks, fullSceneContext, selectionRegion, false);
    }

    /**
     * Computes connected block states for {@code targetLayerBlocks} using {@code fullSceneContext}.
     *
     * @param preserveExplicitStates when true, preserves connection properties that were explicitly
     *                               written on a block (e.g. {@code shape=straight}, {@code north=false},
     *                               {@code type=single}), while still completing omitted properties and
     *                               repairing broken swapped double-chest halves.
     */
    public static AutoConnectResult connect(
            Map<BlockCoord, String> targetLayerBlocks,
            Map<BlockCoord, String> fullSceneContext,
            RegionBox selectionRegion,
            boolean preserveExplicitStates
    ) {
        Map<BlockCoord, String> context = new HashMap<>(fullSceneContext == null ? Map.of() : fullSceneContext);
        context.putAll(targetLayerBlocks);

        Map<BlockCoord, String> result = new HashMap<>(targetLayerBlocks);
        int stairsUpdated = 0;
        int fencesUpdated = 0;
        int wallsUpdated = 0;
        int panesUpdated = 0;
        int doorsCompleted = 0;
        int chestsUpdated = 0;

        // Pass 1: complete lower doors with matching upper halves
        for (Map.Entry<BlockCoord, String> entry : targetLayerBlocks.entrySet()) {
            BlockCoord pos = entry.getKey();
            String raw = entry.getValue();
            if (!BlockStateUtil.isDoor(raw)) {
                continue;
            }
            ParsedState parsed = BlockStateUtil.parse(raw);
            String half = parsed.prop("half", "lower");
            if (!"lower".equals(half)) {
                continue;
            }
            BlockCoord above = new BlockCoord(pos.x(), pos.y() + 1, pos.z());
            if (selectionRegion != null && above.y() >= selectionRegion.sizeY()) {
                continue;
            }
            String existingAbove = context.get(above);
            if (existingAbove == null || BlockStateUtil.isAir(existingAbove) || BlockStateUtil.baseId(existingAbove).equals(parsed.blockId())) {
                String lowerFixed = parsed.with("half", "lower").serialize();
                String upperFixed = parsed.with("half", "upper").serialize();
                if (!Objects.equals(raw, lowerFixed)) {
                    result.put(pos, lowerFixed);
                    context.put(pos, lowerFixed);
                }
                if (!Objects.equals(existingAbove, upperFixed)) {
                    result.put(above, upperFixed);
                    context.put(above, upperFixed);
                    doorsCompleted++;
                }
            }
        }

        // Pass 1.5: repair swapped double-chest halves and pair adjacent matching chests
        chestsUpdated = connectChests(targetLayerBlocks, context, result, preserveExplicitStates);

        // Pass 2: connect stairs, fences, panes/bars, walls
        for (Map.Entry<BlockCoord, String> entry : targetLayerBlocks.entrySet()) {
            BlockCoord pos = entry.getKey();
            String raw = entry.getValue();

            if (BlockStateUtil.isStairs(raw)) {
                String updated = computeStairState(pos, raw, context, preserveExplicitStates);
                if (!Objects.equals(raw, updated)) {
                    result.put(pos, updated);
                    stairsUpdated++;
                }
            } else if (BlockStateUtil.isFence(raw)) {
                String updated = computeFenceState(pos, raw, context, preserveExplicitStates);
                if (!Objects.equals(raw, updated)) {
                    result.put(pos, updated);
                    fencesUpdated++;
                }
            } else if (BlockStateUtil.isPaneOrBars(raw)) {
                String updated = computePaneState(pos, raw, context, preserveExplicitStates);
                if (!Objects.equals(raw, updated)) {
                    result.put(pos, updated);
                    panesUpdated++;
                }
            } else if (BlockStateUtil.isWall(raw)) {
                String updated = computeWallState(pos, raw, context, preserveExplicitStates);
                if (!Objects.equals(raw, updated)) {
                    result.put(pos, updated);
                    wallsUpdated++;
                }
            }
        }

        return new AutoConnectResult(
                result,
                stairsUpdated,
                fencesUpdated,
                wallsUpdated,
                panesUpdated,
                doorsCompleted,
                chestsUpdated
        );
    }

    /**
     * Repairs inverted double-chest halves (where type=left and type=right face outward instead
     * of toward each other) and pairs adjacent same-facing chests with omitted/single types.
     *
     * Minecraft Java convention (ChestBlock.getConnectedDirection):
     *   - type=left  connects toward cw(facing)
     *   - type=right connects toward ccw(facing)
     */
    private static int connectChests(
            Map<BlockCoord, String> targetLayerBlocks,
            Map<BlockCoord, String> context,
            Map<BlockCoord, String> result,
            boolean preserveExplicitStates
    ) {
        List<BlockCoord> chestPositions = new ArrayList<>();
        for (Map.Entry<BlockCoord, String> entry : targetLayerBlocks.entrySet()) {
            if (BlockStateUtil.isDoubleChestCapable(entry.getValue())) {
                chestPositions.add(entry.getKey());
            }
        }
        if (chestPositions.isEmpty()) {
            return 0;
        }
        chestPositions.sort(Comparator.comparingInt(BlockCoord::y)
                .thenComparingInt(BlockCoord::z)
                .thenComparingInt(BlockCoord::x));

        // Snapshot before mutations so swapping one half doesn't confuse the partner half
        Map<BlockCoord, String> snapshot = new HashMap<>(context);
        Set<BlockCoord> handled = new HashSet<>();
        int updated = 0;

        // Sub-pass A: Repair swapped left/right double chests (always fix broken outward halves)
        for (BlockCoord pos : chestPositions) {
            if (handled.contains(pos)) {
                continue;
            }
            String raw = snapshot.get(pos);
            ParsedState st = BlockStateUtil.parse(raw);
            String type = st.prop("type", "single");
            if (!"left".equals(type) && !"right".equals(type)) {
                continue;
            }
            String facing = st.prop("facing", "north");
            String expectedDir = "left".equals(type) ? cw(facing) : ccw(facing);
            String oppositeDir = "left".equals(type) ? ccw(facing) : cw(facing);
            String expectedPartnerType = "left".equals(type) ? "right" : "left";

            BlockCoord expectedPos = offset(pos, expectedDir);
            if (matchesChest(snapshot.get(expectedPos), st.blockId(), facing, expectedPartnerType)) {
                handled.add(pos);
                handled.add(expectedPos);
                continue;
            }

            BlockCoord oppPos = offset(pos, oppositeDir);
            if (matchesChest(snapshot.get(oppPos), st.blockId(), facing, expectedPartnerType)) {
                String fixedSelf = st.with("facing", facing).with("type", expectedPartnerType).serialize();
                result.put(pos, fixedSelf);
                context.put(pos, fixedSelf);
                updated++;
                handled.add(pos);

                if (targetLayerBlocks.containsKey(oppPos)) {
                    ParsedState oppSt = BlockStateUtil.parse(snapshot.get(oppPos));
                    String fixedOpp = oppSt.with("facing", facing).with("type", type).serialize();
                    result.put(oppPos, fixedOpp);
                    context.put(oppPos, fixedOpp);
                    updated++;
                }
                handled.add(oppPos);
            }
        }

        // Sub-pass B: Pair adjacent same-facing chests when type is omitted (or single if !preserveExplicitStates)
        for (BlockCoord pos : chestPositions) {
            if (handled.contains(pos)) {
                continue;
            }
            String raw = context.get(pos);
            ParsedState st = BlockStateUtil.parse(raw);
            boolean hasExplicitType = st.properties().containsKey("type");
            String type = st.prop("type", "single");
            if (!"single".equals(type)) {
                continue;
            }
            if (preserveExplicitStates && hasExplicitType) {
                continue;
            }
            String facing = st.prop("facing", "north");

            // Check clockwise neighbor -> pos becomes type=left, cwPos becomes type=right
            BlockCoord cwPos = offset(pos, cw(facing));
            if (!handled.contains(cwPos) && targetLayerBlocks.containsKey(cwPos)) {
                String cwRaw = context.get(cwPos);
                if (isPairableChestCandidate(cwRaw, st.blockId(), facing, preserveExplicitStates)) {
                    String leftState = st.with("facing", facing).with("type", "left").serialize();
                    String rightState = BlockStateUtil.parse(cwRaw).with("facing", facing).with("type", "right").serialize();
                    if (!Objects.equals(raw, leftState)) {
                        result.put(pos, leftState);
                        context.put(pos, leftState);
                        updated++;
                    }
                    if (!Objects.equals(cwRaw, rightState)) {
                        result.put(cwPos, rightState);
                        context.put(cwPos, rightState);
                        updated++;
                    }
                    handled.add(pos);
                    handled.add(cwPos);
                    continue;
                }
            }

            // Also connect to an existing unpaired half in context (e.g. live world neighbor)
            BlockCoord ccwPos = offset(pos, ccw(facing));
            if (!handled.contains(ccwPos) && matchesChest(context.get(ccwPos), st.blockId(), facing, "left")) {
                String rightState = st.with("facing", facing).with("type", "right").serialize();
                if (!Objects.equals(raw, rightState)) {
                    result.put(pos, rightState);
                    context.put(pos, rightState);
                    updated++;
                }
                handled.add(pos);
            } else if (!handled.contains(cwPos) && matchesChest(context.get(cwPos), st.blockId(), facing, "right")) {
                String leftState = st.with("facing", facing).with("type", "left").serialize();
                if (!Objects.equals(raw, leftState)) {
                    result.put(pos, leftState);
                    context.put(pos, leftState);
                    updated++;
                }
                handled.add(pos);
            }
        }

        return updated;
    }

    private static boolean matchesChest(String raw, String blockId, String facing, String expectedType) {
        if (raw == null || !BlockStateUtil.isDoubleChestCapable(raw)) {
            return false;
        }
        ParsedState p = BlockStateUtil.parse(raw);
        return blockId.equals(p.blockId())
                && facing.equals(p.prop("facing", "north"))
                && expectedType.equals(p.prop("type", "single"));
    }

    private static boolean isPairableChestCandidate(
            String raw,
            String blockId,
            String facing,
            boolean preserveExplicitStates
    ) {
        if (raw == null || !BlockStateUtil.isDoubleChestCapable(raw)) {
            return false;
        }
        ParsedState p = BlockStateUtil.parse(raw);
        if (!blockId.equals(p.blockId()) || !facing.equals(p.prop("facing", "north"))) {
            return false;
        }
        if (!"single".equals(p.prop("type", "single"))) {
            return false;
        }
        return !(preserveExplicitStates && p.properties().containsKey("type"));
    }

    private static String computeStairState(
            BlockCoord pos,
            String raw,
            Map<BlockCoord, String> ctx,
            boolean preserveExplicitStates
    ) {
        ParsedState st = BlockStateUtil.parse(raw);
        if (preserveExplicitStates && st.properties().containsKey("shape")) {
            return raw;
        }
        String facing = st.prop("facing", "north");
        String half = st.prop("half", "bottom");
        String shape = "straight";

        // Outer corner check: block in front (in facing direction) is a perpendicular stair with same half
        BlockCoord frontPos = offset(pos, facing);
        String frontRaw = ctx.get(frontPos);
        if (frontRaw != null && BlockStateUtil.isStairs(frontRaw)) {
            ParsedState front = BlockStateUtil.parse(frontRaw);
            String frontFacing = front.prop("facing", "north");
            if (half.equals(front.prop("half", "bottom")) && isPerpendicular(facing, frontFacing)) {
                String oppositeSide = opposite(frontFacing);
                if (!isSameStairConfig(ctx.get(offset(pos, oppositeSide)), facing, half)) {
                    shape = frontFacing.equals(ccw(facing)) ? "outer_left" : "outer_right";
                }
            }
        }

        // Inner corner check: block behind (opposite facing) is a perpendicular stair with same half
        if ("straight".equals(shape)) {
            BlockCoord backPos = offset(pos, opposite(facing));
            String backRaw = ctx.get(backPos);
            if (backRaw != null && BlockStateUtil.isStairs(backRaw)) {
                ParsedState back = BlockStateUtil.parse(backRaw);
                String backFacing = back.prop("facing", "north");
                if (half.equals(back.prop("half", "bottom")) && isPerpendicular(facing, backFacing)) {
                    if (!isSameStairConfig(ctx.get(offset(pos, backFacing)), facing, half)) {
                        shape = backFacing.equals(ccw(facing)) ? "inner_left" : "inner_right";
                    }
                }
            }
        }

        return st.with("facing", facing).with("half", half).with("shape", shape).serialize();
    }

    private static boolean isSameStairConfig(String raw, String facing, String half) {
        if (raw == null || !BlockStateUtil.isStairs(raw)) {
            return false;
        }
        ParsedState p = BlockStateUtil.parse(raw);
        return facing.equals(p.prop("facing", "north")) && half.equals(p.prop("half", "bottom"));
    }

    private static String computeFenceState(
            BlockCoord pos,
            String raw,
            Map<BlockCoord, String> ctx,
            boolean preserveExplicitStates
    ) {
        ParsedState st = BlockStateUtil.parse(raw);
        boolean isNether = BlockStateUtil.pathOf(raw).equals("nether_brick_fence");
        for (String dir : List.of("north", "east", "south", "west")) {
            if (!preserveExplicitStates || !st.properties().containsKey(dir)) {
                st = st.with(dir, String.valueOf(fenceConnects(ctx.get(offset(pos, dir)), isNether, dir)));
            }
        }
        return st.serialize();
    }

    private static boolean fenceConnects(String neighbor, boolean isNether, String dir) {
        if (neighbor == null || BlockStateUtil.isAir(neighbor)) {
            return false;
        }
        if (BlockStateUtil.isFullSolid(neighbor)) {
            return true;
        }
        if (BlockStateUtil.isFence(neighbor)) {
            boolean neighborNether = BlockStateUtil.pathOf(neighbor).equals("nether_brick_fence");
            return isNether == neighborNether;
        }
        if (BlockStateUtil.isFenceGate(neighbor)) {
            String gateFacing = BlockStateUtil.parse(neighbor).prop("facing", "north");
            return isPerpendicular(dir, gateFacing);
        }
        return false;
    }

    private static String computePaneState(
            BlockCoord pos,
            String raw,
            Map<BlockCoord, String> ctx,
            boolean preserveExplicitStates
    ) {
        ParsedState st = BlockStateUtil.parse(raw);
        for (String dir : List.of("north", "east", "south", "west")) {
            if (!preserveExplicitStates || !st.properties().containsKey(dir)) {
                st = st.with(dir, String.valueOf(paneConnects(ctx.get(offset(pos, dir)))));
            }
        }
        return st.serialize();
    }

    private static boolean paneConnects(String neighbor) {
        if (neighbor == null || BlockStateUtil.isAir(neighbor)) {
            return false;
        }
        return BlockStateUtil.isFullSolid(neighbor)
                || BlockStateUtil.isPaneOrBars(neighbor)
                || BlockStateUtil.isGlass(neighbor)
                || BlockStateUtil.isWall(neighbor);
    }

    private static String computeWallState(
            BlockCoord pos,
            String raw,
            Map<BlockCoord, String> ctx,
            boolean preserveExplicitStates
    ) {
        ParsedState st = BlockStateUtil.parse(raw);
        String above = ctx.get(new BlockCoord(pos.x(), pos.y() + 1, pos.z()));
        boolean solidAbove = above != null && (BlockStateUtil.isFullSolid(above) || BlockStateUtil.isWall(above));

        String n = (preserveExplicitStates && st.properties().containsKey("north"))
                ? st.prop("north", "none")
                : wallSide(ctx.get(offset(pos, "north")), "north", solidAbove);
        String e = (preserveExplicitStates && st.properties().containsKey("east"))
                ? st.prop("east", "none")
                : wallSide(ctx.get(offset(pos, "east")), "east", solidAbove);
        String s = (preserveExplicitStates && st.properties().containsKey("south"))
                ? st.prop("south", "none")
                : wallSide(ctx.get(offset(pos, "south")), "south", solidAbove);
        String w = (preserveExplicitStates && st.properties().containsKey("west"))
                ? st.prop("west", "none")
                : wallSide(ctx.get(offset(pos, "west")), "west", solidAbove);

        boolean straightNS = !"none".equals(n) && !"none".equals(s) && "none".equals(e) && "none".equals(w);
        boolean straightEW = !"none".equals(e) && !"none".equals(w) && "none".equals(n) && "none".equals(s);
        boolean computedUp = !(straightNS || straightEW)
                || (above != null && !BlockStateUtil.isAir(above) && !BlockStateUtil.isWall(above));
        String up = (preserveExplicitStates && st.properties().containsKey("up"))
                ? st.prop("up", "true")
                : String.valueOf(computedUp);

        return st.with("north", n)
                .with("east", e)
                .with("south", s)
                .with("west", w)
                .with("up", up)
                .serialize();
    }

    private static String wallSide(String neighbor, String dir, boolean solidAbove) {
        if (neighbor == null || BlockStateUtil.isAir(neighbor)) {
            return "none";
        }
        boolean connects = BlockStateUtil.isFullSolid(neighbor)
                || BlockStateUtil.isWall(neighbor)
                || BlockStateUtil.isPaneOrBars(neighbor)
                || (BlockStateUtil.isFenceGate(neighbor)
                && isPerpendicular(dir, BlockStateUtil.parse(neighbor).prop("facing", "north")));
        if (!connects) {
            return "none";
        }
        return solidAbove ? "tall" : "low";
    }

    private static BlockCoord offset(BlockCoord pos, String dir) {
        return switch (dir) {
            case "north" -> new BlockCoord(pos.x(), pos.y(), pos.z() - 1);
            case "south" -> new BlockCoord(pos.x(), pos.y(), pos.z() + 1);
            case "east" -> new BlockCoord(pos.x() + 1, pos.y(), pos.z());
            case "west" -> new BlockCoord(pos.x() - 1, pos.y(), pos.z());
            default -> pos;
        };
    }

    private static String opposite(String dir) {
        return switch (dir) {
            case "north" -> "south";
            case "south" -> "north";
            case "east" -> "west";
            case "west" -> "east";
            default -> dir;
        };
    }

    private static String cw(String dir) {
        return switch (dir) {
            case "north" -> "east";
            case "east" -> "south";
            case "south" -> "west";
            case "west" -> "north";
            default -> dir;
        };
    }

    private static String ccw(String dir) {
        return switch (dir) {
            case "north" -> "west";
            case "west" -> "south";
            case "south" -> "east";
            case "east" -> "north";
            default -> dir;
        };
    }

    private static boolean isPerpendicular(String a, String b) {
        boolean aNS = "north".equals(a) || "south".equals(a);
        boolean bNS = "north".equals(b) || "south".equals(b);
        return aNS != bNS;
    }
}
