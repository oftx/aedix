package io.github.oftx.aedix.core.scene;

import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixException.ErrorCode;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.core.selection.SelectionManager;
import io.github.oftx.aedix.core.selection.SelectionState;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VoxelSceneTest {

    private static SelectionState selection10x10x10() {
        SelectionManager m = new SelectionManager(() -> 10_000);
        m.setPos1(new BlockCoord(100, 64, 200));
        return m.setPos2(new BlockCoord(109, 73, 209));
    }

    @Test
    void previewsCommitsUndoesAndRedoesTransactionally() {
        VoxelScene scene = new VoxelScene();
        SelectionState sel = selection10x10x10();

        Map<String, Object> preview = scene.previewOps(
                "op-1", 0L, "shell", false,
                List.of(
                        new VoxelOp.FillBox(new BlockCoord(0, 0, 0), new BlockCoord(2, 0, 2), "minecraft:stone_bricks"),
                        new VoxelOp.SetBlock(new BlockCoord(1, 1, 1), "minecraft:oak_planks")
                ),
                sel
        );
        String previewId = (String) preview.get("preview_id");
        assertEquals(10, preview.get("blocks_changed"));
        assertEquals(0L, scene.revision());
        assertEquals(0, scene.summary().totalVoxels());

        Map<String, Object> commit = scene.commitPreview("op-2", previewId, 0L, sel);
        assertEquals(true, commit.get("committed"));
        assertEquals(1L, scene.revision());
        assertEquals(10, scene.summary().totalVoxels());

        // Idempotent retry with same opId returns identical cached result without advancing revision
        Map<String, Object> retry = scene.commitPreview("op-2", previewId, 0L, sel);
        assertEquals(commit, retry);
        assertEquals(1L, scene.revision());

        // Undo & Redo
        scene.undo("op-3", 1L);
        assertEquals(2L, scene.revision());
        assertEquals(0, scene.summary().totalVoxels());

        scene.redo("op-4", 2L);
        assertEquals(3L, scene.revision());
        assertEquals(10, scene.summary().totalVoxels());
    }

    @Test
    void enforcesOptimisticRevisionGuardAndWriteLock() {
        VoxelScene scene = new VoxelScene();
        SelectionManager m = new SelectionManager(() -> 10_000);
        m.setPos1(new BlockCoord(0, 64, 0));
        m.setPos2(new BlockCoord(9, 73, 9));
        SelectionState lockedSel = m.setWriteLock(
                RegionBox.fromCorners(new BlockCoord(2, 64, 2), new BlockCoord(4, 66, 4))
        );

        // Stale revision rejected
        AedixException stale = assertThrows(AedixException.class, () ->
                scene.previewOps("op-stale", 99L, "wall", false,
                        List.of(new VoxelOp.SetBlock(new BlockCoord(3, 1, 3), "minecraft:stone")), lockedSel));
        assertEquals(ErrorCode.STALE_REVISION, stale.code());

        // Outside write-lock rejected
        AedixException locked = assertThrows(AedixException.class, () ->
                scene.previewOps("op-lock", 0L, "wall", false,
                        List.of(new VoxelOp.SetBlock(new BlockCoord(0, 0, 0), "minecraft:stone")), lockedSel));
        assertEquals(ErrorCode.WRITE_LOCKED, locked.code());

        // Inside write-lock succeeds
        Map<String, Object> ok = scene.previewOps("op-ok", 0L, "wall", false,
                List.of(new VoxelOp.SetBlock(new BlockCoord(3, 1, 3), "minecraft:stone")), lockedSel);
        assertEquals(1, ok.get("blocks_changed"));

        // Discard works cleanly
        Map<String, Object> discarded = scene.discardPreview("op-disc", (String) ok.get("preview_id"));
        assertEquals(true, discarded.get("discarded"));
        assertTrue(scene.summary().pendingPreviewIds().isEmpty());
        assertFalse(scene.findReceipt("op-disc").isEmpty());
    }
}
