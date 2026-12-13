package io.github.oftx.aedix.core.geometry;

import io.github.oftx.aedix.core.geometry.BlockStateUtil.ParsedState;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Automatically updates connectable block states (stairs corner shapes, fences, walls,
 * glass panes / iron bars, and double-tall doors) based on neighboring blocks in the scene.
 */
public final class AutoConnector {

    public record AutoConnectResult(
            Map<BlockCoord, String> updatedLayerBlocks,
            int stairsUpdated,
            int fencesUpdated,
            int wallsUpdated,
            int panesUpdated,
            int doorsCompleted
    ) {
        public int totalUpdated() {
            return stairsUpdated + fencesUpdated + wallsUpdated + panesUpdated + doorsCompleted;
        }
    }

    private AutoConnector() {
    }

    public static AutoConnectResult connect(
            Map<BlockCoord, String> targetLayerBlocks,
            Map<BlockCoord, String> fullSceneContext,
            RegionBox selectionRegion
    ) {
        Map<BlockCoord, String> context = new HashMap<>(fullSceneContext);
        context.putAll(targetLayerBlocks);

        Map<BlockCoord, String> result = new HashMap<>(targetLayerBlocks);
        int stairsUpdated = 0;
        int fencesUpdated = 0;
        int wallsUpdated = 0;
        int panesUpdated = 0;
        int doorsCompleted = 0;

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

        // Pass 2: connect stairs, fences, panes/bars, walls
        for (Map.Entry<BlockCoord, String> entry : targetLayerBlocks.entrySet()) {
            BlockCoord pos = entry.getKey();
            String raw = entry.getValue();

            if (BlockStateUtil.isStairs(raw)) {
                String updated = computeStairState(pos, raw, context);
                if (!Objects.equals(raw, updated)) {
                    result.put(pos, updated);
                    stairsUpdated++;
                }
            } else if (BlockStateUtil.isFence(raw)) {
                String updated = computeFenceState(pos, raw, context);
                if (!Objects.equals(raw, updated)) {
                    result.put(pos, updated);
                    fencesUpdated++;
                }
            } else if (BlockStateUtil.isPaneOrBars(raw)) {
                String updated = computePaneState(pos, raw, context);
                if (!Objects.equals(raw, updated)) {
                    result.put(pos, updated);
                    panesUpdated++;
                }
            } else if (BlockStateUtil.isWall(raw)) {
                String updated = computeWallState(pos, raw, context);
                if (!Objects.equals(raw, updated)) {
                    result.put(pos, updated);
                    wallsUpdated++;
                }
            }
        }

        return new AutoConnectResult(result, stairsUpdated, fencesUpdated, wallsUpdated, panesUpdated, doorsCompleted);
    }

    private static String computeStairState(BlockCoord pos, String raw, Map<BlockCoord, String> ctx) {
        ParsedState st = BlockStateUtil.parse(raw);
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

    private static String computeFenceState(BlockCoord pos, String raw, Map<BlockCoord, String> ctx) {
        ParsedState st = BlockStateUtil.parse(raw);
        boolean isNether = BlockStateUtil.pathOf(raw).equals("nether_brick_fence");
        st = st.with("north", String.valueOf(fenceConnects(ctx.get(offset(pos, "north")), isNether, "north")))
                .with("east", String.valueOf(fenceConnects(ctx.get(offset(pos, "east")), isNether, "east")))
                .with("south", String.valueOf(fenceConnects(ctx.get(offset(pos, "south")), isNether, "south")))
                .with("west", String.valueOf(fenceConnects(ctx.get(offset(pos, "west")), isNether, "west")));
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

    private static String computePaneState(BlockCoord pos, String raw, Map<BlockCoord, String> ctx) {
        ParsedState st = BlockStateUtil.parse(raw);
        st = st.with("north", String.valueOf(paneConnects(ctx.get(offset(pos, "north")))))
                .with("east", String.valueOf(paneConnects(ctx.get(offset(pos, "east")))))
                .with("south", String.valueOf(paneConnects(ctx.get(offset(pos, "south")))))
                .with("west", String.valueOf(paneConnects(ctx.get(offset(pos, "west")))));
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

    private static String computeWallState(BlockCoord pos, String raw, Map<BlockCoord, String> ctx) {
        ParsedState st = BlockStateUtil.parse(raw);
        String above = ctx.get(new BlockCoord(pos.x(), pos.y() + 1, pos.z()));
        boolean solidAbove = above != null && (BlockStateUtil.isFullSolid(above) || BlockStateUtil.isWall(above));

        String n = wallSide(ctx.get(offset(pos, "north")), "north", solidAbove);
        String e = wallSide(ctx.get(offset(pos, "east")), "east", solidAbove);
        String s = wallSide(ctx.get(offset(pos, "south")), "south", solidAbove);
        String w = wallSide(ctx.get(offset(pos, "west")), "west", solidAbove);

        boolean straightNS = !"none".equals(n) && !"none".equals(s) && "none".equals(e) && "none".equals(w);
        boolean straightEW = !"none".equals(e) && !"none".equals(w) && "none".equals(n) && "none".equals(s);
        boolean up = !(straightNS || straightEW) || (above != null && !BlockStateUtil.isAir(above) && !BlockStateUtil.isWall(above));

        return st.with("north", n)
                .with("east", e)
                .with("south", s)
                .with("west", w)
                .with("up", String.valueOf(up))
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
