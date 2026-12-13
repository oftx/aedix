package io.github.oftx.aedix.core.hologram;

import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.scene.VoxelOp;
import io.github.oftx.aedix.core.scene.VoxelScene;
import io.github.oftx.aedix.core.selection.SelectionManager;
import io.github.oftx.aedix.core.selection.SelectionState;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class HologramSnapshotTest {

    @Test
    void buildsWorldMappedSnapshotWithCommittedAndStagedPreviewVoxels() {
        SelectionManager selMgr = new SelectionManager(() -> 10_000);
        selMgr.setPos1(new BlockCoord(100, 64, 200));
        selMgr.setPos2(new BlockCoord(109, 73, 209));
        SelectionState sel = selMgr.snapshot();

        VoxelScene scene = new VoxelScene();
        Map<String, Object> p1 = scene.previewOps("op-p1", 0L, "base", false,
                List.of(new VoxelOp.FillBox(new BlockCoord(0, 0, 0), new BlockCoord(1, 0, 1), "minecraft:stone_bricks")),
                sel);
        scene.commitPreview("op-c1", (String) p1.get("preview_id"), 0L, sel);

        // Stage an uncommitted preview on top
        scene.previewOps("op-p2", 1L, "roof", false,
                List.of(new VoxelOp.SetBlock(new BlockCoord(0, 1, 0), "minecraft:oak_stairs[facing=north]")),
                sel);

        HologramSettings settings = new HologramSettings();
        HologramSnapshot snap = HologramSnapshot.build(sel, scene, settings);

        assertEquals(5, snap.voxels().size());
        assertEquals(1, snap.stagedPreviewCount());
        HologramVoxel committed = snap.get(new BlockCoord(100, 64, 200));
        assertNotNull(committed);
        assertEquals("minecraft:stone_bricks", committed.blockState());
        assertFalse(committed.stagedPreview());

        HologramVoxel staged = snap.get(new BlockCoord(100, 65, 200));
        assertNotNull(staged);
        assertEquals("minecraft:oak_stairs[facing=north]", staged.blockState());
        assertTrue(staged.stagedPreview());

        // Turning off pending previews hides uncommitted staged blocks
        settings.setShowPendingPreviews(false);
        HologramSnapshot committedOnly = HologramSnapshot.build(sel, scene, settings);
        assertEquals(4, committedOnly.voxels().size());
        assertEquals(0, committedOnly.stagedPreviewCount());
        assertNull(committedOnly.get(new BlockCoord(100, 65, 200)));
    }

    @Test
    void filtersBySliceModeAndPreservesSliceBoundaryFaces() {
        SelectionManager selMgr = new SelectionManager(() -> 10_000);
        selMgr.setPos1(new BlockCoord(10, 60, 20));
        selMgr.setPos2(new BlockCoord(15, 65, 25));
        SelectionState sel = selMgr.snapshot();

        VoxelScene scene = new VoxelScene();
        Map<String, Object> p1 = scene.previewOps("op-p1", 0L, "pillar", false,
                List.of(new VoxelOp.FillBox(new BlockCoord(0, 0, 0), new BlockCoord(0, 4, 0), "minecraft:stone")),
                sel);
        scene.commitPreview("op-c1", (String) p1.get("preview_id"), 0L, sel);

        HologramSettings settings = new HologramSettings();
        settings.setSliceSingleY(62);
        HologramSnapshot single = HologramSnapshot.build(sel, scene, settings);
        assertEquals(1, single.voxels().size());
        assertNotNull(single.get(new BlockCoord(10, 62, 20)));
        assertTrue(settings.isAtSliceEdge(62, 1));
        assertTrue(settings.isAtSliceEdge(62, -1));
        assertFalse(settings.isAtSliceEdge(62, 0));

        settings.setSliceBelowY(62);
        HologramSnapshot below = HologramSnapshot.build(sel, scene, settings);
        assertEquals(3, below.voxels().size()); // Y=60, 61, 62
        assertTrue(settings.isAtSliceEdge(62, 1));
        assertFalse(settings.isAtSliceEdge(62, -1));

        settings.setEnabled(false);
        assertTrue(HologramSnapshot.build(sel, scene, settings).isEmpty());
    }

    @Test
    void classifiesWorldDiffKindsAccurately() {
        assertEquals(DiffKind.MATCH, HologramSnapshot.classifyDiff("minecraft:stone", "minecraft:stone"));
        assertEquals(DiffKind.MATCH, HologramSnapshot.classifyDiff("minecraft:air", "minecraft:cave_air"));
        assertEquals(DiffKind.MISSING, HologramSnapshot.classifyDiff("minecraft:oak_planks", "minecraft:air"));
        assertEquals(DiffKind.EXTRA, HologramSnapshot.classifyDiff("minecraft:air", "minecraft:dirt"));
        assertEquals(DiffKind.WRONG_BLOCK, HologramSnapshot.classifyDiff("minecraft:stone_bricks", "minecraft:sand"));
        assertEquals(DiffKind.WRONG_STATE, HologramSnapshot.classifyDiff(
                "minecraft:oak_stairs[facing=north,half=bottom]",
                "minecraft:oak_stairs[facing=south,half=bottom]"
        ));
    }

    @Test
    void clampsAlphaAndIncrementsSettingsVersion() {
        HologramSettings settings = new HologramSettings();
        long v0 = settings.version();
        settings.setAlpha(0.01f);
        assertEquals(0.10f, settings.alpha(), 0.0001f);
        assertTrue(settings.version() > v0);

        settings.setAlpha(5.0f);
        assertEquals(1.0f, settings.alpha(), 0.0001f);
    }
}
