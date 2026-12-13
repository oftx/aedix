package io.github.oftx.aedix.core.lint;

import io.github.oftx.aedix.core.geometry.BlockStateUtil;
import io.github.oftx.aedix.core.lint.ArchitecturalLinter.LintIssue;
import io.github.oftx.aedix.core.lint.ArchitecturalLinter.Severity;
import io.github.oftx.aedix.core.model.BlockCoord;

import java.util.List;
import java.util.Map;

/**
 * Checks adjacent double-door pairs for identical hinge orientations (e.g. both {@code hinge=left}),
 * which causes handles to sit on the same side instead of meeting symmetrically in the center.
 */
public final class DoubleDoorHingeRule implements LintRule {

    public static final String RULE_ID = "double_door_hinge";

    @Override
    public String id() {
        return RULE_ID;
    }

    @Override
    public void check(LintContext ctx, List<LintIssue> issues, int cap) {
        Map<BlockCoord, String> blocks = ctx.solidBlocks();
        for (Map.Entry<BlockCoord, String> entry : blocks.entrySet()) {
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
            String facing = parsed.prop("facing", "north");
            // Check only positive perpendicular direction so each adjacent double-door pair is evaluated once
            int nx = ("north".equals(facing) || "south".equals(facing)) ? 1 : 0;
            int nz = ("east".equals(facing) || "west".equals(facing)) ? 1 : 0;

            BlockCoord pos = entry.getKey();
            BlockCoord neighborPos = new BlockCoord(pos.x() + nx, pos.y(), pos.z() + nz);
            String neighborState = blocks.get(neighborPos);
            if (neighborState == null || !BlockStateUtil.isDoor(neighborState)) {
                continue;
            }
            var neighborParsed = BlockStateUtil.parse(neighborState);
            if (!"lower".equals(neighborParsed.prop("half", "lower"))) {
                continue;
            }
            if (!facing.equals(neighborParsed.prop("facing", "north"))) {
                continue;
            }

            String hingeA = parsed.prop("hinge", "left");
            String hingeB = neighborParsed.prop("hinge", "left");
            if (hingeA.equals(hingeB)) {
                String opposite = "left".equals(hingeA) ? "right" : "left";
                issues.add(new LintIssue(
                        RULE_ID,
                        Severity.WARNING,
                        neighborPos,
                        "Adjacent double doors at " + pos + " and " + neighborPos
                                + " (facing=" + facing + ") both use hinge=" + hingeA + ".",
                        "Set one door's hinge to '" + opposite + "' (on both lower and upper halves) so the double doors open symmetrically."
                ));
            }
        }
    }
}
