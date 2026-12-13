package io.github.oftx.aedix.core.eval;

import io.github.oftx.aedix.core.lint.ArchitecturalLinter;
import io.github.oftx.aedix.core.lint.ArchitecturalLinter.LintReport;
import io.github.oftx.aedix.core.lint.DoubleDoorHingeRule;
import io.github.oftx.aedix.core.lint.TerrainFitRule;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.core.preview.OffscreenPreviewRenderer;
import io.github.oftx.aedix.core.preview.PreviewCamera;
import io.github.oftx.aedix.core.preview.PreviewCamera.RenderMode;
import io.github.oftx.aedix.core.scene.VoxelScene;
import io.github.oftx.aedix.core.script.AedixScriptEngine;
import io.github.oftx.aedix.core.selection.SelectionState;
import io.github.oftx.aedix.core.terrain.TerrainSampler;
import io.github.oftx.aedix.core.terrain.TerrainSnapshot;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Step 4 A/B evaluation suite for Visual Self-Review & Architectural Linting:
 * 1. terrain_fit rule vs legacy floating_support on partially cantilevered cliff buildings & buried doorways.
 * 2. double_door_hinge rule in full lint and quickPreviewWarnings.
 * 3. OffscreenPreviewRenderer RenderMode.SLOPE heatmap and 'eye' arrival view preset.
 */
class ReviewAndLintEvalTest {

    @Test
    void terrainFitCatchesHalfHangingCliffCottageMissedByFloatingSupport() {
        var scenario = SyntheticWorlds.steepSlope();
        RegionBox region = scenario.scanBox();
        BlockCoord origin = region.min();
        TerrainSnapshot terrain = TerrainSampler.sample(scenario.world(), region);

        // Build a cottage straddling the cliff drop at x=12..19, z=10..17, floor at y=16 (matches uphill side groundY=15)
        // Uphill side (x=16..19) is grounded, so legacy floating_support floods from uphill and reports 0 errors,
        // while downhill side (x=12..15, local groundY=10..11) hovers 4-5 blocks in mid-air!
        String naiveScript = """
                fill(12, 16, 10, 19, 16, 17, "minecraft:oak_planks")
                hollow(12, 17, 10, 19, 20, 17, "minecraft:oak_planks")
                """;
        var naiveRes = AedixScriptEngine.execute(naiveScript, region, origin, terrain, null, null,
                AedixScriptEngine.ScriptLimits.defaults());

        LintReport legacyReport = ArchitecturalLinter.lint(
                naiveRes.blocks(), region, origin, terrain, Set.of("floating_support"), 50);
        LintReport terrainFitNaive = ArchitecturalLinter.lint(
                naiveRes.blocks(), region, origin, terrain, Set.of(TerrainFitRule.RULE_ID), 50);

        // Grounded version using foundation()
        String groundedScript = """
                foundation(12, 10, 19, 17, 16, "minecraft:cobblestone", "solid")
                fill(12, 16, 10, 19, 16, 17, "minecraft:oak_planks")
                hollow(12, 17, 10, 19, 20, 17, "minecraft:oak_planks")
                """;
        var groundedRes = AedixScriptEngine.execute(groundedScript, region, origin, terrain, null, null,
                AedixScriptEngine.ScriptLimits.defaults());
        LintReport terrainFitGrounded = ArchitecturalLinter.lint(
                groundedRes.blocks(), region, origin, terrain, Set.of(TerrainFitRule.RULE_ID), 50);

        System.out.printf("EVAL[terrain_fit_cliff] legacy_floating_errors=%d terrain_fit_naive_errors=%d terrain_fit_grounded_errors=%d%n",
                legacyReport.errorCount(), terrainFitNaive.errorCount(), terrainFitGrounded.errorCount());

        assertEquals(0, legacyReport.errorCount(), "Legacy floating_support misses half-hanging cliff cottage");
        assertTrue(terrainFitNaive.errorCount() > 0, "terrain_fit must catch suspended slope footprint");
        assertEquals(0, terrainFitGrounded.errorCount(), "foundation()-grounded cottage must pass terrain_fit");
    }

    @Test
    void terrainFitCatchesBuriedDoorwayOnSlope() {
        var scenario = SyntheticWorlds.steepSlope();
        RegionBox region = scenario.scanBox();
        BlockCoord origin = region.min();
        TerrainSnapshot terrain = TerrainSampler.sample(scenario.world(), region);

        // Uphill at x=25, z=15 has a high groundY; place a door well below natural terrain
        int uphillLocalGround = terrain.groundY(25, 15) - origin.y();
        int buriedY = uphillLocalGround - 3;

        Map<BlockCoord, String> blocks = new LinkedHashMap<>();
        blocks.put(new BlockCoord(25, buriedY - 1, 15), "minecraft:stone_bricks");
        blocks.put(new BlockCoord(25, buriedY, 15), "minecraft:oak_door[facing=west,half=lower,hinge=left]");
        blocks.put(new BlockCoord(25, buriedY + 1, 15), "minecraft:oak_door[facing=west,half=upper,hinge=left]");

        LintReport buriedReport = ArchitecturalLinter.lint(
                blocks, region, origin, terrain, Set.of(TerrainFitRule.RULE_ID), 50);

        // Place door properly above ground
        Map<BlockCoord, String> clearBlocks = new LinkedHashMap<>();
        clearBlocks.put(new BlockCoord(25, uphillLocalGround, 15), "minecraft:stone_bricks");
        clearBlocks.put(new BlockCoord(25, uphillLocalGround + 1, 15), "minecraft:oak_door[facing=west,half=lower,hinge=left]");
        clearBlocks.put(new BlockCoord(25, uphillLocalGround + 2, 15), "minecraft:oak_door[facing=west,half=upper,hinge=left]");

        LintReport clearReport = ArchitecturalLinter.lint(
                clearBlocks, region, origin, terrain, Set.of(TerrainFitRule.RULE_ID), 50);

        System.out.printf("EVAL[terrain_fit_door] buried_errors=%d clear_errors=%d%n",
                buriedReport.errorCount(), clearReport.errorCount());

        assertTrue(buriedReport.errorCount() > 0, "Buried doorway must trigger terrain_fit ERROR");
        assertEquals(0, clearReport.errorCount(), "Above-ground doorway must pass terrain_fit");
    }

    @Test
    void doubleDoorHingeDetectsIdenticalHingesAndPassesSymmetricPair() {
        Map<BlockCoord, String> badDoors = new LinkedHashMap<>();
        badDoors.put(new BlockCoord(4, 1, 4), "minecraft:oak_door[facing=south,half=lower,hinge=left]");
        badDoors.put(new BlockCoord(4, 2, 4), "minecraft:oak_door[facing=south,half=upper,hinge=left]");
        badDoors.put(new BlockCoord(5, 1, 4), "minecraft:oak_door[facing=south,half=lower,hinge=left]");
        badDoors.put(new BlockCoord(5, 2, 4), "minecraft:oak_door[facing=south,half=upper,hinge=left]");

        LintReport badReport = ArchitecturalLinter.lint(
                badDoors, null, new BlockCoord(0, 0, 0), null, Set.of(DoubleDoorHingeRule.RULE_ID), 50);
        List<String> quickWarnings = ArchitecturalLinter.quickPreviewWarnings(badDoors, null, 10);

        Map<BlockCoord, String> goodDoors = new LinkedHashMap<>();
        goodDoors.put(new BlockCoord(4, 1, 4), "minecraft:oak_door[facing=south,half=lower,hinge=left]");
        goodDoors.put(new BlockCoord(4, 2, 4), "minecraft:oak_door[facing=south,half=upper,hinge=left]");
        goodDoors.put(new BlockCoord(5, 1, 4), "minecraft:oak_door[facing=south,half=lower,hinge=right]");
        goodDoors.put(new BlockCoord(5, 2, 4), "minecraft:oak_door[facing=south,half=upper,hinge=right]");

        LintReport goodReport = ArchitecturalLinter.lint(
                goodDoors, null, new BlockCoord(0, 0, 0), null, Set.of(DoubleDoorHingeRule.RULE_ID), 50);

        System.out.printf("EVAL[double_door_hinge] bad_warnings=%d quick_preview_warnings=%d good_warnings=%d%n",
                badReport.warningCount(), quickWarnings.size(), goodReport.warningCount());

        assertEquals(1, badReport.warningCount(), "Mismatched double door hinges must produce 1 warning");
        assertTrue(quickWarnings.stream().anyMatch(w -> w.contains("double_door_hinge")),
                "quickPreviewWarnings must include double_door_hinge");
        assertEquals(0, goodReport.warningCount(), "Symmetric left+right double doors must pass");
    }

    @Test
    void slopeHeatmapAndEyeViewRenderValidDistinguishablePreviews() {
        var scenario = SyntheticWorlds.steepSlope();
        RegionBox region = scenario.scanBox();
        BlockCoord origin = region.min();
        TerrainSnapshot terrain = TerrainSampler.sample(scenario.world(), region);

        VoxelScene scene = new VoxelScene();
        SelectionState sel = SelectionState.empty(0);
        String script = """
                foundation(12, 10, 19, 17, 11, "minecraft:cobblestone", "solid")
                fill(12, 11, 10, 19, 11, 17, "minecraft:oak_planks")
                hollow(12, 12, 10, 19, 15, 17, "minecraft:oak_planks")
                """;
        var res = AedixScriptEngine.execute(script, region, origin, terrain, null, null,
                AedixScriptEngine.ScriptLimits.defaults());
        scene.previewBlockMap("eval-op", null, "main", true, res.blocks(), sel, origin, "eval", List.of());

        PreviewCamera slopeCam = PreviewCamera.fromPreset(
                "top", null, null, null, null, RenderMode.SLOPE, true, true, null, 320, 240);
        var slopeOut = OffscreenPreviewRenderer.render(scene, region, origin, terrain, scenario.world(), slopeCam, true);

        PreviewCamera eyeCam = PreviewCamera.fromPreset(
                "eye", null, null, null, null, RenderMode.TEXTURED, true, true, null, 320, 240);
        var eyeOut = OffscreenPreviewRenderer.render(scene, region, origin, terrain, scenario.world(), eyeCam, true);

        // Count warm red/orange cliff-heatmap pixels and green flat-heatmap pixels in SLOPE mode
        int warmCliffPixels = 0;
        int flatGreenPixels = 0;
        int highlightBuildPixels = 0;
        for (int argb : slopeOut.argbPixels()) {
            int r = (argb >> 16) & 0xFF;
            int g = (argb >> 8) & 0xFF;
            int b = argb & 0xFF;
            if (r > 150 && r > g + 35 && r > b + 50) {
                warmCliffPixels++;
            } else if (g > r + 15 && g > b + 10 && g > 70) {
                flatGreenPixels++;
            } else if (b > 170 && g > 160 && r < 140) {
                highlightBuildPixels++;
            }
        }

        System.out.printf("EVAL[preview_slope_eye] slope_png=%dB eye_png=%dB terrain_voxels=%d warm_cliff_px=%d flat_green_px=%d build_cyan_px=%d%n",
                slopeOut.pngBytes().length, eyeOut.pngBytes().length, slopeOut.terrainVoxels(),
                warmCliffPixels, flatGreenPixels, highlightBuildPixels);

        assertTrue(slopeOut.pngBytes().length > 1000, "SLOPE mode must encode a valid PNG");
        assertTrue(eyeOut.pngBytes().length > 1000, "eye preset must encode a valid PNG");
        assertEquals(1.35, eyeCam.zoom(), 1e-6, "eye preset default zoom should be 1.35");
        assertEquals(6.0, eyeCam.pitchDeg(), 1e-6, "eye preset pitch should be low player arrival angle");
        assertTrue(warmCliffPixels > 20, "SLOPE heatmap on steep_slope must render warm orange/red cliff pixels");
        assertTrue(flatGreenPixels > 50, "SLOPE heatmap must render muted green flat pixels");
        assertTrue(highlightBuildPixels > 50, "SLOPE heatmap must highlight staged building voxels in cyan");
        assertFalse(slopeOut.terrainVoxels() == 0, "SLOPE mode must render terrain voxels");
    }
}
