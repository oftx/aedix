package io.github.oftx.aedix.core.preview;

import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.core.preview.PreviewCamera.RenderMode;
import io.github.oftx.aedix.core.scene.VoxelOp;
import io.github.oftx.aedix.core.scene.VoxelScene;
import io.github.oftx.aedix.core.selection.SelectionManager;
import io.github.oftx.aedix.core.terrain.TerrainSampler;
import io.github.oftx.aedix.core.terrain.TerrainSnapshot;
import io.github.oftx.aedix.world.WorldReader;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OffscreenPreviewRendererTest {

    @Test
    void rendersSingleViewAndMultiAngleContactSheetPngs() {
        SelectionManager sel = new SelectionManager(() -> 100_000);
        sel.setPos1(new BlockCoord(0, 64, 0));
        sel.setPos2(new BlockCoord(11, 75, 11));
        RegionBox region = sel.snapshot().region().orElseThrow();

        WorldReader world = new WorldReader() {
            @Override public boolean isWorldLoaded() { return true; }
            @Override public String currentDimensionId() { return "minecraft:overworld"; }
            @Override public int minBuildY() { return -64; }
            @Override public int maxBuildY() { return 319; }
            @Override public String getBlockId(BlockCoord c) { return c.y() <= 64 ? "minecraft:grass_block" : "minecraft:air"; }
            @Override public String getBlockStateString(BlockCoord c) { return getBlockId(c); }
        };
        TerrainSnapshot terrain = TerrainSampler.sample(world, region);

        VoxelScene scene = new VoxelScene();
        var prv = scene.previewOps("prev-op-1", 0L, "house", false, List.of(
                new VoxelOp.FillBox(new BlockCoord(2, 0, 2), new BlockCoord(6, 0, 6), "minecraft:stone_bricks"),
                new VoxelOp.HollowBox(new BlockCoord(2, 1, 2), new BlockCoord(6, 4, 6), "minecraft:oak_planks"),
                new VoxelOp.SetBlock(new BlockCoord(4, 1, 6), "minecraft:oak_door[facing=south,half=lower]"),
                new VoxelOp.SetBlock(new BlockCoord(4, 2, 6), "minecraft:oak_door[facing=south,half=upper]"),
                new VoxelOp.SetBlock(new BlockCoord(2, 5, 2), "minecraft:spruce_stairs[facing=south,half=bottom]")
        ), sel.snapshot());
        scene.commitPreview("prev-commit-1", (String) prv.get("preview_id"), 0L, sel.snapshot());

        // 1. Single textured isometric view
        PreviewCamera cam = PreviewCamera.fromPreset("iso_ne", null, null, null, null,
                RenderMode.TEXTURED, true, true, null, 320, 240);
        var out = OffscreenPreviewRenderer.render(scene, region, terrain, world, cam, true);
        assertEquals(320, out.width());
        assertEquals(240, out.height());
        assertTrue(out.renderedVoxels() > 50);
        assertTrue(out.terrainVoxels() > 0);
        assertTrue(out.pngBytes().length > 500);
        // Check PNG magic header (89 50 4E 47)
        assertEquals((byte) 0x89, out.pngBytes()[0]);
        assertEquals((byte) 0x50, out.pngBytes()[1]);
        assertEquals((byte) 0x4E, out.pngBytes()[2]);
        assertEquals((byte) 0x47, out.pngBytes()[3]);

        // 2. Clay mode + Y-slice reduces rendered voxel count
        PreviewCamera slicedClay = PreviewCamera.fromPreset("top", null, null, null, null,
                RenderMode.CLAY, false, true, 1, 240, 180);
        var slicedOut = OffscreenPreviewRenderer.render(scene, region, terrain, world, slicedClay, true);
        assertTrue(slicedOut.renderedVoxels() < out.renderedVoxels());
        assertEquals(0, slicedOut.terrainVoxels());

        // 3. 4-angle contact sheet
        var sheet = OffscreenPreviewRenderer.renderContactSheet(
                scene, region, terrain, world,
                List.of("iso_ne", "iso_sw", "front", "top"),
                RenderMode.DIFF, true, true, null, 640, 480
        );
        assertEquals(640, sheet.width());
        assertEquals(480, sheet.height());
        assertTrue(sheet.pngBytes().length > 1000);
    }

    @Test
    void usesTextureProviderInTexturedModeAndSkipsInClayMode() {
        SelectionManager sel = new SelectionManager(() -> 100_000);
        sel.setPos1(new BlockCoord(0, 64, 0));
        sel.setPos2(new BlockCoord(5, 69, 5));
        RegionBox region = sel.snapshot().region().orElseThrow();

        VoxelScene scene = new VoxelScene();
        var prv = scene.previewOps("tex-op-1", 0L, "cube", false, List.of(
                new VoxelOp.FillBox(new BlockCoord(1, 1, 1), new BlockCoord(3, 3, 3), "minecraft:stone_bricks")
        ), sel.snapshot());
        scene.commitPreview("tex-commit-1", (String) prv.get("preview_id"), 0L, sel.snapshot());

        int[] checker = new int[]{0xFFFF00FF, 0xFF00FFFF, 0xFF00FFFF, 0xFFFF00FF};
        BlockTextureProvider.FaceTexture tex = new BlockTextureProvider.FaceTexture(2, 2, checker);
        int[] calls = {0};

        BlockTextureProvider previous = OffscreenPreviewRenderer.textureProvider();
        try {
            OffscreenPreviewRenderer.setTextureProvider((state, face) -> {
                calls[0]++;
                return tex;
            });

            PreviewCamera texCam = PreviewCamera.fromPreset("iso_ne", null, null, null, null,
                    RenderMode.TEXTURED, false, true, null, 200, 160);
            var texOut = OffscreenPreviewRenderer.render(scene, region, null, null, texCam, false);
            assertTrue(calls[0] > 0, "Texture provider should be invoked in TEXTURED mode");

            int callsAfterTextured = calls[0];
            PreviewCamera clayCam = PreviewCamera.fromPreset("iso_ne", null, null, null, null,
                    RenderMode.CLAY, false, true, null, 200, 160);
            var clayOut = OffscreenPreviewRenderer.render(scene, region, null, null, clayCam, false);
            assertEquals(callsAfterTextured, calls[0], "Texture provider should NOT be invoked in CLAY mode");
            assertEquals(texOut.renderedVoxels(), clayOut.renderedVoxels());
        } finally {
            OffscreenPreviewRenderer.setTextureProvider(previous);
        }
    }
}
