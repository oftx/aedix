package io.github.oftx.aedix.client.render;

import io.github.oftx.aedix.client.AedixClientMod;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.core.selection.SelectionState;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.phys.AABB;

/**
 * Native Minecraft 26.3 Gizmos renderer for Aedix site selections and local write-locks.
 */
public final class SelectionGizmoRenderer {

    private static final int PRIMARY_STROKE_ARGB = 0xFF34D399;   // Emerald
    private static final int PRIMARY_FILL_ARGB = 0x2234D399;     // Subtle emerald fill
    private static final int LOCK_STROKE_ARGB = 0xFFF59E0B;      // Amber
    private static final int LOCK_FILL_ARGB = 0x2AF59E0B;        // Subtle amber fill
    private static final int CORNER_STROKE_ARGB = 0xFF38BDF8;    // Sky blue
    private static final int CORNER_FILL_ARGB = 0x3338BDF8;

    private SelectionGizmoRenderer() {
    }

    public static void register() {
        LevelExtractionEvents.END_EXTRACTION.register(context -> {
            if (AedixClientMod.service() == null) {
                return;
            }
            SelectionState state = AedixClientMod.service().selection().snapshot();
            if (state.region().isPresent()) {
                RegionBox box = state.region().get();
                AABB primaryBox = toAabb(box, 0.01);
                Gizmos.cuboid(primaryBox, GizmoStyle.strokeAndFill(PRIMARY_STROKE_ARGB, 2.5f, PRIMARY_FILL_ARGB));

                if (state.writeLock().isPresent()) {
                    RegionBox lock = state.writeLock().get();
                    AABB lockBox = toAabb(lock, 0.03);
                    Gizmos.cuboid(lockBox, GizmoStyle.strokeAndFill(LOCK_STROKE_ARGB, 3.0f, LOCK_FILL_ARGB));
                }
            } else {
                state.pos1().ifPresent(c -> drawSingleCorner(c, "pos1"));
                state.pos2().ifPresent(c -> drawSingleCorner(c, "pos2"));
            }
        });
    }

    private static void drawSingleCorner(BlockCoord coord, String label) {
        BlockPos pos = new BlockPos(coord.x(), coord.y(), coord.z());
        Gizmos.cuboid(pos, 0.01f, GizmoStyle.strokeAndFill(CORNER_STROKE_ARGB, 2.5f, CORNER_FILL_ARGB));
        Gizmos.billboardTextOverBlock(label, pos, 1, CORNER_STROKE_ARGB, 0.75f);
    }

    private static AABB toAabb(RegionBox box, double expand) {
        return new AABB(
                box.min().x() - expand,
                box.min().y() - expand,
                box.min().z() - expand,
                box.max().x() + 1.0 + expand,
                box.max().y() + 1.0 + expand,
                box.max().z() + 1.0 + expand
        );
    }
}
