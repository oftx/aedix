package io.github.oftx.aedix.core.lint;

import io.github.oftx.aedix.core.geometry.BlockStateUtil;
import io.github.oftx.aedix.core.lint.ArchitecturalLinter.LintIssue;
import io.github.oftx.aedix.core.lint.ArchitecturalLinter.Severity;
import io.github.oftx.aedix.core.model.BlockCoord;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;

/**
 * Terrain-fit lint rule checking how a structure sits on natural sloping ground:
 * 1. Ground-floor footprint columns suspended over a slope drop with an air gap to terrain.
 * 2. Doorways buried below the natural terrain surface without excavation or grading.
 */
public final class TerrainFitRule implements LintRule {

    public static final String RULE_ID = "terrain_fit";

    @Override
    public String id() {
        return RULE_ID;
    }

    @Override
    public void check(LintContext ctx, List<LintIssue> issues, int cap) {
        if (ctx.terrain() == null || ctx.solidBlocks().isEmpty() || issues.size() >= cap) {
            return;
        }
        checkSuspendedFootprint(ctx, issues, cap);
        if (issues.size() < cap) {
            checkBuriedDoorways(ctx, issues, cap);
        }
    }

    private static void checkSuspendedFootprint(LintContext ctx, List<LintIssue> issues, int cap) {
        record ColumnLow(int minY, String state) {}

        Map<Long, ColumnLow> lowestPerColumn = new HashMap<>();
        int buildingMinY = Integer.MAX_VALUE;

        for (Map.Entry<BlockCoord, String> entry : ctx.solidBlocks().entrySet()) {
            BlockCoord pos = entry.getKey();
            String state = entry.getValue();
            if (!BlockStateUtil.isFullSolid(state)) {
                continue;
            }
            buildingMinY = Math.min(buildingMinY, pos.y());
            long key = packXZ(pos.x(), pos.z());
            ColumnLow prev = lowestPerColumn.get(key);
            if (prev == null || pos.y() < prev.minY()) {
                lowestPerColumn.put(key, new ColumnLow(pos.y(), state));
            }
        }

        if (lowestPerColumn.isEmpty()) {
            return;
        }

        int suspendedColumns = 0;
        int maxGap = 0;
        BlockCoord worstCoord = null;
        int worstGroundY = 0;

        for (Map.Entry<Long, ColumnLow> entry : lowestPerColumn.entrySet()) {
            ColumnLow col = entry.getValue();
            // Ignore upper-story cantilevers, eaves, and balconies well above the base floor
            if (col.minY() > buildingMinY + 1) {
                continue;
            }
            int lx = unpackX(entry.getKey());
            int lz = unpackZ(entry.getKey());
            OptionalInt groundOpt = ctx.localGroundY(lx, lz);
            if (groundOpt.isEmpty()) {
                continue;
            }
            int localGroundY = groundOpt.getAsInt();
            int gap = col.minY() - (localGroundY + 1);
            if (gap >= 1) {
                suspendedColumns++;
                if (gap > maxGap) {
                    maxGap = gap;
                    worstCoord = new BlockCoord(lx, col.minY(), lz);
                    worstGroundY = localGroundY;
                }
            }
        }

        if (suspendedColumns > 0 && worstCoord != null && issues.size() < cap) {
            issues.add(new LintIssue(
                    RULE_ID,
                    Severity.ERROR,
                    worstCoord,
                    suspendedColumns + " ground-floor footprint column(s) hover above sloping terrain "
                            + "(max air gap " + maxGap + " block(s) at " + worstCoord
                            + ", terrain local groundY=" + worstGroundY + ").",
                    "Use foundation(x1, z1, x2, z2, topY, block) or gradePad(...) in script.run_script to anchor the structure to the slope."
            ));
        }
    }

    private static void checkBuriedDoorways(LintContext ctx, List<LintIssue> issues, int cap) {
        for (Map.Entry<BlockCoord, String> entry : ctx.solidBlocks().entrySet()) {
            if (issues.size() >= cap) {
                return;
            }
            String state = entry.getValue();
            if (!BlockStateUtil.isDoor(state)) {
                continue;
            }
            var parsed = BlockStateUtil.parse(state);
            if (!"lower".equals(parsed.prop("half", "lower"))) {
                continue;
            }
            BlockCoord pos = entry.getKey();
            // Under an overhang/cave ceiling, top-down groundY records the rock roof rather than the cave floor.
            if (!isUnderOverhang(ctx, pos.x(), pos.z())) {
                OptionalInt doorGround = ctx.localGroundY(pos.x(), pos.z());
                if (doorGround.isPresent() && doorGround.getAsInt() >= pos.y() + 1) {
                    issues.add(new LintIssue(
                            RULE_ID,
                            Severity.ERROR,
                            pos,
                            "Doorway at " + pos + " is buried below natural terrain surface (local groundY="
                                    + doorGround.getAsInt() + " >= doorY+1).",
                            "Raise the floor elevation to site_analysis.recommended_floor_y or excavate/grade an approach with gradePad(...)."
                    ));
                    continue;
                }
            }

            // Also check immediate exterior approach in front of the door if terrain rises into it
            String facing = parsed.prop("facing", "north");
            int dx = "east".equals(facing) ? 1 : ("west".equals(facing) ? -1 : 0);
            int dz = "south".equals(facing) ? 1 : ("north".equals(facing) ? -1 : 0);
            int ax = pos.x() + dx;
            int az = pos.z() + dz;
            if (!isUnderOverhang(ctx, ax, az)) {
                OptionalInt approachGround = ctx.localGroundY(ax, az);
                if (approachGround.isPresent() && approachGround.getAsInt() >= pos.y() + 1) {
                    // Only flag if the building itself hasn't placed a solid floor/step at this approach column
                    boolean hasInteriorBlock = ctx.solidBlocks().containsKey(new BlockCoord(ax, pos.y() - 1, az))
                            || ctx.solidBlocks().containsKey(new BlockCoord(ax, pos.y() + 2, az));
                    if (!hasInteriorBlock) {
                        issues.add(new LintIssue(
                                RULE_ID,
                                Severity.ERROR,
                                new BlockCoord(ax, pos.y(), az),
                                "Doorway approach at (" + ax + ", " + pos.y() + ", " + az
                                        + ") is blocked by rising terrain (local groundY=" + approachGround.getAsInt() + ").",
                                "Grade the entrance pad with gradePad(...) or relocate the doorway to the downhill/flat side."
                        ));
                    }
                }
            }
        }
    }

    private static boolean isUnderOverhang(LintContext ctx, int localX, int localZ) {
        if (ctx.terrain() == null) {
            return false;
        }
        int tx = ctx.origin().x() + localX - ctx.terrain().region().min().x();
        int tz = ctx.origin().z() + localZ - ctx.terrain().region().min().z();
        if (tx < 0 || tx >= ctx.terrain().region().sizeX() || tz < 0 || tz >= ctx.terrain().region().sizeZ()) {
            return false;
        }
        return ctx.terrain().hasOverhangSpace(tx, tz);
    }

    private static long packXZ(int x, int z) {
        return (((long) x) << 32) | (z & 0xFFFFFFFFL);
    }

    private static int unpackX(long packed) {
        return (int) (packed >> 32);
    }

    private static int unpackZ(long packed) {
        return (int) packed;
    }
}
