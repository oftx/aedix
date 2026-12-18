package io.github.oftx.aedix.core.eval;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.oftx.aedix.core.AedixService;
import io.github.oftx.aedix.core.MainThreadDispatcher;
import io.github.oftx.aedix.core.config.AedixConfig;
import io.github.oftx.aedix.core.lint.ArchitecturalLinter;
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
import io.github.oftx.aedix.core.terrain.SiteAnalyzer;
import io.github.oftx.aedix.core.terrain.TerrainSampler;
import io.github.oftx.aedix.core.terrain.TerrainSnapshot;
import io.github.oftx.aedix.mcp.McpJsonRpcHandler;
import io.github.oftx.aedix.mcp.McpToolRegistry;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biomes;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exhaustive headless Minecraft 26.3 real-world test suite covering almost all biomes,
 * all 3 vanilla dimensions (Overworld, Nether, End), additional vanilla structures,
 * all 4 roof styles, door/headroom/terrain_fit linting, transforms, .litematic roundtrip,
 * world height limits (Y=-64 & Y=319), and distant negative X/Z coordinates.
 */
class RealWorld26ExhaustiveSuiteTest {

    private static final long TEST_SEED = 263002L;
    private static HeadlessMinecraft26World world;
    private static Path outputDir;

    @BeforeAll
    static void bootWorld() throws Exception {
        long t0 = System.nanoTime();
        world = HeadlessMinecraft26World.create(TEST_SEED, true);
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        outputDir = Path.of("build", "test-outputs", "realworld26");
        Files.createDirectories(outputDir);
        System.out.printf(Locale.ROOT,
                "%n[HeadlessMC26-Exhaustive] Booted 26.3 multi-dimension world (seed=%d) in %d ms%n",
                TEST_SEED, ms);
    }

    @AfterAll
    static void shutdownWorld() {
        if (world != null) {
            world.close();
        }
    }

    @Test
    void case4_extremeMountainPeaksAndSnowSlopes() throws Exception {
        BlockCoord origin = new BlockCoord(0, 100, 0);
        Optional<BlockCoord> mountainOpt = world.locateNearestBiome(
                h -> h.is(Biomes.JAGGED_PEAKS) || h.is(Biomes.STONY_PEAKS)
                        || h.is(Biomes.FROZEN_PEAKS) || h.is(Biomes.SNOWY_SLOPES)
                        || h.is(Biomes.WINDSWEPT_HILLS) || h.is(Biomes.WINDSWEPT_GRAVELLY_HILLS),
                origin, 4096);
        assertTrue(mountainOpt.isPresent(), "Expected a mountain/peaks biome within 4096 blocks");
        BlockCoord peak = mountainOpt.get();
        world.preloadRegion(peak.x() - 32, peak.x() + 32, peak.z() - 32, peak.z() + 32);

        // Pick steepest 31x31 window near the peak
        BlockCoord bestPeak = peak;
        TerrainSnapshot bestSnap = null;
        SiteAnalyzer.SiteAnalysis bestSa = null;
        int bestCliffs = -1;
        for (int dx = -16; dx <= 16; dx += 8) {
            for (int dz = -16; dz <= 16; dz += 8) {
                int cx = peak.x() + dx;
                int cz = peak.z() + dz;
                int sy = world.getSurfaceY(cx, cz);
                RegionBox box = new RegionBox(new BlockCoord(cx - 15, sy - 24, cz - 15), new BlockCoord(cx + 15, sy + 24, cz + 15));
                TerrainSnapshot snap = TerrainSampler.sample(world, box);
                SiteAnalyzer.SiteAnalysis sa = SiteAnalyzer.analyze(snap);
                if (sa.cliffColumns() > bestCliffs) {
                    bestCliffs = sa.cliffColumns();
                    bestPeak = new BlockCoord(cx, sy, cz);
                    bestSnap = snap;
                    bestSa = sa;
                }
            }
        }
        assertNotNull(bestSnap);
        assertNotNull(bestSa);
        assertTrue(bestSa.cliffColumns() >= 20,
                "Mountain peak should have >=20 cliff columns, got " + bestSa.cliffColumns());

        // Build a mountain chalet with gradePad + pillars foundation + gable roof
        final BlockCoord site = bestPeak;
        int floorLocalY = Math.max(1, bestSnap.maxGroundY() - site.y() - 2);
        String chaletScript = String.format(Locale.ROOT, """
                foundation(-3, -3, 3, 3, %d, "minecraft:cobblestone", "pillars", 3);
                fill(-3, %d, -3, 3, %d, 3, "minecraft:spruce_planks");
                hollow(-3, %d, -3, 3, %d, 3, "minecraft:stone_bricks");
                fill(-2, %d, -2, 2, %d, 2, "minecraft:air");
                roof(-3, %d, -3, 3, 3, "gable", "minecraft:spruce_stairs", "minecraft:spruce_planks", 1, "x");
                weather(-3, %d, -3, 3, %d, 3, "minecraft:stone_bricks", ["minecraft:cracked_stone_bricks", "minecraft:mossy_stone_bricks"], 2.0, 0.35);
                """, floorLocalY, floorLocalY, floorLocalY,
                floorLocalY + 1, floorLocalY + 4,
                floorLocalY + 1, floorLocalY + 4,
                floorLocalY + 5,
                floorLocalY + 1, floorLocalY + 4);

        var res = AedixScriptEngine.execute(
                chaletScript, null, site, bestSnap,
                (wx, wz) -> TerrainSampler.sampleColumn(world, wx, wz, site.y() + 32, site.y() - 32),
                (wx, wy, wz) -> world.getBlockId(new BlockCoord(wx, wy, wz)),
                AedixScriptEngine.ScriptLimits.defaults());
        var lint = ArchitecturalLinter.lint(
                res.blocks(), null, site, bestSnap,
                Set.of("floating_support", TerrainFitRule.RULE_ID, DoubleDoorHingeRule.RULE_ID), 50);

        VoxelScene scene = new VoxelScene();
        scene.previewBlockMap("mountain-chalet", null, "main", true, res.blocks(),
                SelectionState.empty(0), site, "mountain", List.of());
        var slopeOut = OffscreenPreviewRenderer.render(scene, bestSnap.region(), site, bestSnap, world,
                PreviewCamera.fromPreset("top", null, null, null, null, RenderMode.SLOPE, true, true, null, 480, 360), true);
        Files.write(outputDir.resolve("04_mountain_slope.png"), slopeOut.pngBytes());

        System.out.printf(Locale.ROOT,
                "EXHAUSTIVE[mountain] pos=%s biome=%s y_range=[%d..%d] cliffs=%d blocks=%d lint_err=%d lint_warn=%d%n",
                site, world.getBiomeId(site), bestSnap.minGroundY(), bestSnap.maxGroundY(),
                bestSa.cliffColumns(), res.blocks().size(), lint.errorCount(), lint.warningCount());
        if (lint.errorCount() > 0) {
            lint.issues().forEach(i -> System.out.println("  MOUNTAIN LINT: " + i));
        }
        assertEquals(0, lint.errorCount(), "Mountain chalet with foundation() + gable roof must pass lint");
    }

    @Test
    void case5_denseForestCanopyAndVegetationFiltering() {
        Optional<BlockCoord> forestOpt = world.locateNearestBiome(
                h -> h.is(Biomes.JUNGLE) || h.is(Biomes.DARK_FOREST)
                        || h.is(Biomes.OLD_GROWTH_SPRUCE_TAIGA) || h.is(Biomes.FOREST),
                new BlockCoord(0, 70, 0), 3072);
        assertTrue(forestOpt.isPresent(), "Expected a dense forest/jungle biome within 3072 blocks");
        BlockCoord forest = forestOpt.get();
        world.preloadRegion(forest.x() - 24, forest.x() + 24, forest.z() - 24, forest.z() + 24);

        RegionBox box = new RegionBox(
                new BlockCoord(forest.x() - 15, forest.y() - 24, forest.z() - 15),
                new BlockCoord(forest.x() + 15, forest.y() + 24, forest.z() + 15)
        );
        TerrainSnapshot snap = TerrainSampler.sample(world, box);
        SiteAnalyzer.SiteAnalysis sa = SiteAnalyzer.analyze(snap);

        System.out.printf(Locale.ROOT,
                "EXHAUSTIVE[forest] pos=%s biome=%s veg_filtered=%d man_made_false_pos=%d rec_floor_y=%s%n",
                forest, world.getBiomeId(forest), snap.vegetationFilteredCount(), sa.manMadeColumns(), sa.recommendedFloorY());

        assertTrue(snap.vegetationFilteredCount() > 50,
                "Dense forest canopy must filter >50 leaves/grass/vines, got " + snap.vegetationFilteredCount());
        assertEquals(0, sa.manMadeColumns(),
                "Natural forest/jungle trees must NOT trigger man_made false positives, got " + sa.manMadeColumns());
        assertNotNull(sa.recommendedFloorY(), "Forest floor should still yield a valid recommendedFloorY");
    }

    @Test
    void case6_deepOceanAllWaterSurfaceSafety() throws Exception {
        Optional<BlockCoord> oceanOpt = world.locateNearestBiome(
                h -> h.is(Biomes.DEEP_OCEAN) || h.is(Biomes.DEEP_COLD_OCEAN)
                        || h.is(Biomes.DEEP_LUKEWARM_OCEAN) || h.is(Biomes.OCEAN),
                new BlockCoord(0, 64, 0), 4096);
        assertTrue(oceanOpt.isPresent(), "Expected an ocean biome within 4096 blocks");
        BlockCoord ocean = oceanOpt.get();
        world.preloadRegion(ocean.x() - 24, ocean.x() + 24, ocean.z() - 24, ocean.z() + 24);

        RegionBox box = new RegionBox(
                new BlockCoord(ocean.x() - 15, 40, ocean.z() - 15),
                new BlockCoord(ocean.x() + 15, 80, ocean.z() + 15)
        );
        TerrainSnapshot snap = TerrainSampler.sample(world, box);
        SiteAnalyzer.SiteAnalysis sa = SiteAnalyzer.analyze(snap);

        String pathScript = """
                groundPath([[-10, -10], [10, 10]], 3, "minecraft:cobblestone", "minecraft:mossy_cobblestone");
                """;
        var pathRes = AedixScriptEngine.execute(
                pathScript, null, new BlockCoord(ocean.x(), 63, ocean.z()), snap,
                (wx, wz) -> TerrainSampler.sampleColumn(world, wx, wz, 80, 40),
                (wx, wy, wz) -> world.getBlockId(new BlockCoord(wx, wy, wz)),
                AedixScriptEngine.ScriptLimits.defaults());

        var slopeOut = OffscreenPreviewRenderer.render(
                new VoxelScene(), box, new BlockCoord(ocean.x(), 63, ocean.z()), snap, world,
                PreviewCamera.fromPreset("top", null, null, null, null, RenderMode.SLOPE, true, true, null, 320, 240), true);
        Files.write(outputDir.resolve("06_ocean_slope.png"), slopeOut.pngBytes());

        System.out.printf(Locale.ROOT,
                "EXHAUSTIVE[ocean] pos=%s biome=%s water_cols=%d/%d dry_cols=%d path_blocks=%d slope_png=%dB%n",
                ocean, world.getBiomeId(ocean), snap.waterColumns(), 31 * 31, sa.naturalDryColumns(),
                pathRes.blocks().size(), slopeOut.pngBytes().length);

        assertTrue(snap.waterColumns() >= 600, "Deep ocean should have >=600 water columns, got " + snap.waterColumns());
        assertEquals(0, pathRes.blocks().size(), "groundPath must place 0 blocks in open ocean");
        assertTrue(slopeOut.pngBytes().length > 1000, "Ocean SLOPE preview must encode valid PNG");
    }

    @Test
    void case7_theNetherBedrockCeilingAndOutpost() throws Exception {
        HeadlessMinecraft26World.DimensionView nether = world.dimension(Level.NETHER);
        nether.preloadRegion(-48, 48, -48, 48);

        assertEquals("minecraft:the_nether", nether.currentDimensionId());
        assertEquals(0, nether.minBuildY());
        assertEquals("minecraft:bedrock", nether.getBlockId(new BlockCoord(0, 127, 0)),
                "Nether roof at Y=127 must be genuine bedrock");

        // Find an open Nether cavern floor above lava sea (Y=32..100) with >= 6 blocks of open air
        BlockCoord netherFloor = findOpenCavernFloor(nether, -40, 40, -40, 40, 32, 95);
        assertNotNull(netherFloor, "Expected an open Nether floor in [-40..40]");

        RegionBox netherBox = new RegionBox(
                new BlockCoord(netherFloor.x() - 12, Math.max(0, netherFloor.y() - 8), netherFloor.z() - 12),
                new BlockCoord(netherFloor.x() + 12, Math.min(127, netherFloor.y() + 20), netherFloor.z() + 12)
        );
        TerrainSnapshot snap = TerrainSampler.sample(nether, netherBox);
        SiteAnalyzer.SiteAnalysis sa = SiteAnalyzer.analyze(snap);

        // Test MCP scan_world_blocks cuboids compression in the Nether
        AedixService service = new AedixService(AedixConfig.defaults(), nether, MainThreadDispatcher.direct());
        service.setSceneOrigin(netherFloor);
        McpJsonRpcHandler handler = new McpJsonRpcHandler(new McpToolRegistry(service));
        String optScan = callDomain(handler, "world", "scan_world_blocks", String.format(Locale.ROOT,
                "{\"min\":[%d,%d,%d],\"max\":[%d,%d,%d],\"surface_only\":true,\"format\":\"cuboids\"}",
                netherFloor.x() - 8, netherFloor.y() - 2, netherFloor.z() - 8,
                netherFloor.x() + 8, netherFloor.y() + 10, netherFloor.z() + 8));
        JsonObject scanSc = extractStructured(optScan);
        assertFalse(scanSc.get("truncated").getAsBoolean(), "Nether cuboids scan should not truncate");

        // Build a Blackstone Nether outpost and lint it
        String netherScript = """
                foundation(-2, -2, 2, 2, 1, "minecraft:polished_blackstone_bricks", "pillars", 2);
                fill(-2, 1, -2, 2, 1, 2, "minecraft:nether_bricks");
                hollow(-2, 2, -2, 2, 4, 2, "minecraft:polished_blackstone_bricks");
                fill(-1, 2, -1, 1, 4, 1, "minecraft:air");
                roof(-2, 5, -2, 2, 2, "hip", "minecraft:nether_brick_stairs", "minecraft:nether_bricks", 0, "x");
                """;
        var res = AedixScriptEngine.execute(
                netherScript, null, netherFloor, snap,
                (wx, wz) -> TerrainSampler.sampleColumn(nether, wx, wz, Math.min(126, netherFloor.y() + 16), Math.max(0, netherFloor.y() - 16)),
                (wx, wy, wz) -> nether.getBlockId(new BlockCoord(wx, wy, wz)),
                AedixScriptEngine.ScriptLimits.defaults());
        var lint = ArchitecturalLinter.lint(
                res.blocks(), null, netherFloor, snap,
                Set.of("floating_support", TerrainFitRule.RULE_ID), 50);

        System.out.printf(Locale.ROOT,
                "EXHAUSTIVE[nether] floor=%s biome=%s overhangs=%d scan_cuboids=%d/%d outpost_blocks=%d lint_err=%d%n",
                netherFloor, nether.getBiomeId(netherFloor), sa.overhangColumns(),
                scanSc.getAsJsonArray("cuboids").size(), scanSc.get("total_matching_blocks").getAsInt(),
                res.blocks().size(), lint.errorCount());

        assertTrue(sa.overhangColumns() > 0, "Nether cavern under ceiling must detect overhangs");
        assertEquals(0, lint.errorCount(), "Nether outpost must pass lint with 0 errors");
    }

    @Test
    void case8_theEndIslandEdgeAndTrueVoid() {
        HeadlessMinecraft26World.DimensionView end = world.dimension(Level.END);
        end.preloadRegion(-96, 96, -96, 96);

        assertEquals("minecraft:the_end", end.currentDimensionId());

        // Walk outward along +X from (0, 0) to find the exact edge of the central End island where End Stone meets Void
        int edgeX = 0;
        for (int x = 0; x <= 90; x++) {
            int sy = end.getSurfaceY(x, 0);
            if (sy < 10) {
                edgeX = Math.max(0, x - 1);
                break;
            }
        }
        int edgeY = Math.max(40, end.getSurfaceY(edgeX, 0));
        BlockCoord edgeOrigin = new BlockCoord(edgeX, edgeY, 0);
        RegionBox edgeBox = new RegionBox(
                new BlockCoord(edgeX - 10, 0, -10),
                new BlockCoord(edgeX + 10, 100, 10)
        );
        TerrainSnapshot snap = TerrainSampler.sample(end, edgeBox);
        SiteAnalyzer.SiteAnalysis sa = SiteAnalyzer.analyze(snap);

        long voidChars = sa.asciiMap().stream()
                .flatMapToInt(String::chars)
                .filter(c -> c == '?')
                .count();

        // Build straddling the End island edge + true Void; foundation() must NOT run away into the void
        String endScript = """
                foundation(-2, -2, 4, 2, 1, "minecraft:end_stone_bricks", "solid");
                fill(-2, 1, -2, 4, 1, 2, "minecraft:purpur_block");
                """;
        var res = AedixScriptEngine.execute(
                endScript, null, edgeOrigin, snap,
                (wx, wz) -> TerrainSampler.sampleColumn(end, wx, wz, 100, 0),
                (wx, wy, wz) -> end.getBlockId(new BlockCoord(wx, wy, wz)),
                AedixScriptEngine.ScriptLimits.defaults());

        // Lint must not crash on NO_GROUND columns
        var lint = ArchitecturalLinter.lint(
                res.blocks(), null, edgeOrigin, snap,
                Set.of("floating_support", TerrainFitRule.RULE_ID), 50);

        System.out.printf(Locale.ROOT,
                "EXHAUSTIVE[the_end] edge=%s ground_cols=%d void_ascii_cells=%d blocks=%d lint_issues=%d%n",
                edgeOrigin, snap.groundColumns(), voidChars, res.blocks().size(), lint.issues().size());

        assertTrue(snap.groundColumns() > 0 && snap.groundColumns() < 21 * 21,
                "End island edge must contain both End Stone and Void columns, got groundColumns=" + snap.groundColumns());
        assertTrue(voidChars > 0, "SiteAnalyzer ASCII map must mark true End void columns with '?'");
        assertTrue(res.blocks().size() > 0 && res.blocks().size() <= 500,
                "foundation() over true End void must stay safely bounded, got " + res.blocks().size());
    }

    @Test
    void case9_ruinedPortalNonVillageStructure() {
        Optional<BlockCoord> portalOpt = world.locateNearestStructure(StructureTags.RUINED_PORTAL, new BlockCoord(0, 64, 0), 120);
        assertTrue(portalOpt.isPresent(), "Expected a real 26.3 Ruined Portal within 120 chunks");
        BlockCoord portal = portalOpt.get();
        world.preloadRegion(portal.x() - 24, portal.x() + 24, portal.z() - 24, portal.z() + 24);

        AedixService service = new AedixService(AedixConfig.defaults(), world, MainThreadDispatcher.direct());
        service.setSceneOrigin(portal);
        McpJsonRpcHandler handler = new McpJsonRpcHandler(new McpToolRegistry(service));

        RegionBox scanBox = new RegionBox(
                new BlockCoord(portal.x() - 10, Math.max(world.minBuildY(), portal.y() - 8), portal.z() - 10),
                new BlockCoord(portal.x() + 10, Math.min(world.maxBuildY(), portal.y() + 14), portal.z() + 10)
        );
        String scanResp = callDomain(handler, "world", "scan_world_blocks", String.format(Locale.ROOT,
                "{\"min\":[%d,%d,%d],\"max\":[%d,%d,%d],\"surface_only\":true,\"format\":\"cuboids\"}",
                scanBox.min().x(), scanBox.min().y(), scanBox.min().z(),
                scanBox.max().x(), scanBox.max().y(), scanBox.max().z()));
        JsonObject sc = extractStructured(scanResp);
        JsonArray cuboids = sc.getAsJsonArray("cuboids");
        int expanded = 0;
        for (JsonElement el : cuboids) {
            JsonArray c = el.getAsJsonArray();
            expanded += (c.get(3).getAsInt() - c.get(0).getAsInt() + 1)
                    * (c.get(4).getAsInt() - c.get(1).getAsInt() + 1)
                    * (c.get(5).getAsInt() - c.get(2).getAsInt() + 1);
        }
        int totalExposed = sc.get("total_matching_blocks").getAsInt();
        assertEquals(totalExposed, expanded, "Ruined portal cuboid encoding must be 100% lossless");
        assertFalse(sc.get("truncated").getAsBoolean(), "Ruined portal cuboids scan must not truncate");

        System.out.printf(Locale.ROOT,
                "EXHAUSTIVE[ruined_portal] pos=%s biome=%s cuboids=%d/%d truncated=%s%n",
                portal, world.getBiomeId(portal), cuboids.size(), totalExposed, sc.get("truncated").getAsBoolean());
    }

    @Test
    void case10_allFourRoofStylesDoubleDoorAndHeadroomMatrix() {
        List<String> roofStyles = List.of("gable", "hip", "shed", "cone");
        for (String style : roofStyles) {
            String script = String.format(Locale.ROOT, """
                    fill(0, 0, 0, 8, 0, 6, "minecraft:stone_bricks");
                    hollow(0, 1, 0, 8, 4, 6, "minecraft:oak_planks");
                    fill(1, 1, 1, 7, 4, 5, "minecraft:air");
                    set(3, 1, 6, "minecraft:oak_door[facing=north,half=lower,hinge=left]");
                    set(3, 2, 6, "minecraft:oak_door[facing=north,half=upper,hinge=left]");
                    set(4, 1, 6, "minecraft:oak_door[facing=north,half=lower,hinge=right]");
                    set(4, 2, 6, "minecraft:oak_door[facing=north,half=upper,hinge=right]");
                    roof(0, 5, 0, 8, 6, "%s", "minecraft:spruce_stairs", "minecraft:spruce_planks", 1, "x");
                    """, style);
            var res = AedixScriptEngine.execute(
                    script, null, new BlockCoord(0, 64, 0), null, null, null,
                    AedixScriptEngine.ScriptLimits.defaults());
            var lint = ArchitecturalLinter.lint(
                    res.blocks(), null, new BlockCoord(0, 64, 0), null,
                    Set.of("floating_support", "headroom", DoubleDoorHingeRule.RULE_ID), 50);
            System.out.printf(Locale.ROOT,
                    "EXHAUSTIVE[roof:%s] blocks=%d steps=%d lint_err=%d lint_warn=%d%n",
                    style, res.blocks().size(), res.stepsExecuted(), lint.errorCount(), lint.warningCount());
            if (lint.errorCount() > 0 || lint.warningCount() > 0) {
                lint.issues().forEach(i -> System.out.println("  ROOF(" + style + ") ISSUE: " + i));
            }
            assertEquals(0, lint.errorCount(), "Roof style '" + style + "' must have 0 lint errors");
            assertEquals(0, lint.warningCount(), "Roof style '" + style + "' with symmetric double doors must have 0 warnings");
        }
    }

    @Test
    void case11_transformRoundtripLitematicRoundtripAndWorldLimits() throws Exception {
        Path tempSchemDir = Files.createTempDirectory("aedix-litematic-roundtrip-");
        try {
            AedixService service = new AedixService(
                    AedixConfig.defaults(), world, null, MainThreadDispatcher.direct(),
                    tempSchemDir, () -> 4189);
            service.setSceneOrigin(new BlockCoord(0, 70, 0));

            // 1. Build a directional structure with stairs, doors, logs, slabs
            String buildScript = """
                    fill(0, 0, 0, 4, 0, 4, "minecraft:cobblestone");
                    hollow(0, 1, 0, 4, 3, 4, "minecraft:oak_planks");
                    fill(1, 1, 1, 3, 3, 3, "minecraft:air");
                    set(2, 1, 4, "minecraft:oak_door[facing=north,half=lower,hinge=left]");
                    set(2, 2, 4, "minecraft:oak_door[facing=north,half=upper,hinge=left]");
                    set(0, 1, 0, "minecraft:oak_log[axis=y]");
                    roof(0, 4, 0, 4, 4, "gable", "minecraft:spruce_stairs", "minecraft:spruce_planks", 0, "x");
                    """;
            var res = AedixScriptEngine.execute(
                    buildScript, null, service.effectiveOrigin(), null, null, null,
                    AedixScriptEngine.ScriptLimits.defaults());
            var staged = service.scene().previewBlockMap(
                    "rt-build", null, "main", true, res.blocks(),
                    SelectionState.empty(0), service.effectiveOrigin(), "test", List.of());
            service.scene().commitPreview("rt-commit", String.valueOf(staged.get("preview_id")),
                    service.scene().revision(), SelectionState.empty(0), service.effectiveOrigin());

            Map<BlockCoord, String> original = Map.copyOf(service.scene().mergedBlocks());

            // 2. Transform roundtrip: rotate 90 deg x 4 == original (same block count & exact blockstates)
            for (int i = 0; i < 4; i++) {
                service.transformScene("rot-" + i, service.scene().revision(), 90, "none", new BlockCoord(0, 0, 0), new BlockCoord(2, 0, 2));
            }
            Map<BlockCoord, String> after4Rot = service.scene().mergedBlocks();
            assertEquals(original.size(), after4Rot.size(), "4x90 rotation must preserve exact block count");
            assertEquals(original, after4Rot, "4x90 rotation must restore exact coordinates and blockstates");

            // Mirror X twice == original
            service.transformScene("mir-1", service.scene().revision(), 0, "x", new BlockCoord(0, 0, 0), new BlockCoord(2, 0, 2));
            service.transformScene("mir-2", service.scene().revision(), 0, "x", new BlockCoord(0, 0, 0), new BlockCoord(2, 0, 2));
            assertEquals(original, service.scene().mergedBlocks(), "2x mirror-X must restore exact coordinates and blockstates");

            // 3. Litematic export -> clear -> re-import exact roundtrip
            Map<String, Object> exported = service.exportLitematic("real26_roundtrip", "aedix", "test", false);
            assertEquals(true, exported.get("exported"));
            String fileName = String.valueOf(exported.get("file_name"));

            AedixService service2 = new AedixService(
                    AedixConfig.defaults(), world, null, MainThreadDispatcher.direct(),
                    tempSchemDir, () -> 4189);
            service2.setSceneOrigin(new BlockCoord(0, 70, 0));
            Map<String, Object> reimported = service2.importLitematic(
                    fileName, "reimported", new BlockCoord(0, 0, 0), true, "imp-1", null, true);
            assertEquals(true, reimported.get("imported"));
            Map<BlockCoord, String> originalNonAir = original.entrySet().stream()
                    .filter(e -> !"minecraft:air".equals(e.getValue()))
                    .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
            assertEquals(originalNonAir, service2.scene().mergedBlocks(),
                    "Litematic export -> import roundtrip must be 100% block-for-block and state-for-state identical");

            // 4. World height limits (Y=-64 bedrock floor & Y=319 build ceiling) + distant negative X/Z (-4096, -4096)
            world.preloadRegion(-4112, -4080, -4112, -4080);
            assertEquals("minecraft:bedrock", world.getBlockId(new BlockCoord(-4096, -64, -4096)),
                    "Y=-64 at distant negative X/Z (-4096,-4096) must be bedrock");
            RegionBox bedrockBox = new RegionBox(new BlockCoord(-4104, -64, -4104), new BlockCoord(-4088, -50, -4088));
            TerrainSnapshot bedrockSnap = TerrainSampler.sample(world, bedrockBox);
            assertTrue(bedrockSnap.groundColumns() > 0, "Sampling at Y=-64 bedrock limit must succeed");

            RegionBox ceilingBox = new RegionBox(new BlockCoord(-4104, 305, -4104), new BlockCoord(-4088, 319, -4088));
            TerrainSnapshot ceilingSnap = TerrainSampler.sample(world, ceilingBox);
            assertEquals(0, ceilingSnap.groundColumns(), "Sampling at Y=305..319 open sky ceiling must cleanly report 0 ground");

            System.out.printf(Locale.ROOT,
                    "EXHAUSTIVE[roundtrip_limits] orig_blocks=%d rot4_exact=true mirror2_exact=true litematic_exact=true litematic_bytes=%s neg_xz_bedrock=%s ceiling_safe=true%n",
                    original.size(), exported.get("size_bytes"),
                    world.getBlockId(new BlockCoord(-4096, -64, -4096)));
        } finally {
            try (var walk = Files.walk(tempSchemDir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (Exception ignored) {}
                });
            }
        }
    }

    @Test
    void case12_lavaPowderSnowGradePadCutAndCaveFloorPenetration() {
        // 1. Powder snow & lava classification
        assertTrue(io.github.oftx.aedix.core.terrain.BlockClassifier.isVegetationOrClutter("minecraft:powder_snow"));
        assertTrue(io.github.oftx.aedix.core.terrain.BlockClassifier.isLava("minecraft:lava"));
        assertTrue(io.github.oftx.aedix.core.terrain.BlockClassifier.isFluid("minecraft:lava"));

        // 2. Real 26.3 Nether: enclosed ceiling floor penetration + lava sea protection
        HeadlessMinecraft26World.DimensionView nether = world.dimension(Level.NETHER);
        nether.preloadRegion(-64, 64, -64, 64);

        // Find a Nether column where a solid ceiling sits 6..24 blocks above the cavern floor
        BlockCoord enclosedFloor = null;
        int ceilingY = -1;
        findEnclosed:
        for (int x = -48; x <= 48; x += 2) {
            for (int z = -48; z <= 48; z += 2) {
                for (int y = 32; y <= 105; y++) {
                    String floorId = nether.getBlockId(new BlockCoord(x, y, z));
                    if (floorId.equals("minecraft:air") || floorId.equals("minecraft:cave_air")
                            || floorId.equals("minecraft:lava") || floorId.equals("minecraft:fire")) {
                        continue;
                    }
                    int airGap = 0;
                    int foundCeil = -1;
                    for (int dy = 1; dy <= 24; dy++) {
                        String id = nether.getBlockId(new BlockCoord(x, y + dy, z));
                        if (id.equals("minecraft:air") || id.equals("minecraft:cave_air")) {
                            airGap++;
                        } else {
                            if (airGap >= 5) {
                                foundCeil = y + dy;
                            }
                            break;
                        }
                    }
                    if (foundCeil > 0) {
                        enclosedFloor = new BlockCoord(x, y, z);
                        ceilingY = foundCeil;
                        break findEnclosed;
                    }
                }
            }
        }
        assertNotNull(enclosedFloor, "Expected an enclosed Nether cavern floor with ceiling within 24 blocks");
        assertTrue(ceilingY > enclosedFloor.y() + 5, "Expected solid rock ceiling above Nether cavern floor");
        // Sample with scanTop right inside the solid ceiling rock!
        TerrainSampler.ColumnSample penetrated = TerrainSampler.sampleColumn(
                nether, enclosedFloor.x(), enclosedFloor.z(), ceilingY, Math.max(0, enclosedFloor.y() - 4));
        assertTrue(penetrated.hasOverhangSpace(), "Enclosed ceiling column must set hasOverhangSpace=true");
        assertEquals(enclosedFloor.y(), penetrated.groundY(),
                "TerrainSampler must penetrate ceiling rock to land on actual cavern floor, not ceilingY=" + ceilingY);

        // Find real lava sea columns in the Nether (Y=31) and verify groundPath skips lava
        BlockCoord lavaPos = null;
        outer:
        for (int x = -60; x <= 60; x += 2) {
            for (int z = -60; z <= 60; z += 2) {
                if ("minecraft:lava".equals(nether.getBlockId(new BlockCoord(x, 31, z)))
                        && "minecraft:air".equals(nether.getBlockId(new BlockCoord(x, 32, z)))
                        && "minecraft:air".equals(nether.getBlockId(new BlockCoord(x, 33, z)))) {
                    lavaPos = new BlockCoord(x, 31, z);
                    break outer;
                }
            }
        }
        assertNotNull(lavaPos, "Expected real Nether lava sea at Y=31 within [-60..60]");
        RegionBox lavaBox = new RegionBox(
                new BlockCoord(lavaPos.x() - 6, 28, lavaPos.z() - 6),
                new BlockCoord(lavaPos.x() + 6, 44, lavaPos.z() + 6));
        TerrainSnapshot lavaSnap = TerrainSampler.sample(nether, lavaBox);
        int lavaCols = 0;
        for (int lx = 0; lx < lavaSnap.region().sizeX(); lx++) {
            for (int lz = 0; lz < lavaSnap.region().sizeZ(); lz++) {
                if ("minecraft:lava".equals(lavaSnap.surfaceBlock(lx, lz)) && lavaSnap.isWater(lx, lz)) {
                    lavaCols++;
                }
            }
        }
        assertTrue(lavaCols > 0, "TerrainSampler must classify real Nether lava as non-buildable fluid (lavaCols > 0)");
        var lavaPathRes = AedixScriptEngine.execute(
                "groundPath([[-4, 0], [4, 0]], 3, \"minecraft:blackstone\");",
                null, lavaPos, lavaSnap,
                (wx, wz) -> TerrainSampler.sampleColumn(nether, wx, wz, 44, 28),
                (wx, wy, wz) -> nether.getBlockId(new BlockCoord(wx, wy, wz)),
                AedixScriptEngine.ScriptLimits.defaults());
        final BlockCoord lavaOrigin = lavaPos;
        long placedOnLava = lavaPathRes.blocks().keySet().stream().filter(c -> {
            int tx = lavaOrigin.x() + c.x() - lavaSnap.region().min().x();
            int tz = lavaOrigin.z() + c.z() - lavaSnap.region().min().z();
            return tx >= 0 && tx < lavaSnap.region().sizeX()
                    && tz >= 0 && tz < lavaSnap.region().sizeZ()
                    && "minecraft:lava".equals(lavaSnap.surfaceBlock(tx, tz));
        }).count();
        assertEquals(0, placedOnLava, "groundPath must place 0 blocks on real Nether lava");

        // 3. gradePad() cut-slope excavation on SyntheticWorlds.steepSlope() (uphill groundY > targetY)
        var slopeScenario = SyntheticWorlds.steepSlope();
        TerrainSnapshot slopeSnap = TerrainSampler.sample(slopeScenario.world(), slopeScenario.scanBox());
        BlockCoord slopeOrigin = new BlockCoord(16, 64, 16);
        var gradeRes = AedixScriptEngine.execute(
                "gradePad(-3, -3, 3, 3, 2, 2, \"minecraft:grass_block\", \"minecraft:dirt\");",
                null, slopeOrigin, slopeSnap,
                (wx, wz) -> TerrainSampler.sampleColumn(slopeScenario.world(), wx, wz, 88, 50),
                (wx, wy, wz) -> slopeScenario.world().getBlockId(new BlockCoord(wx, wy, wz)),
                AedixScriptEngine.ScriptLimits.defaults());
        long excavatedAir = gradeRes.blocks().values().stream().filter("minecraft:air"::equals).count();
        assertTrue(excavatedAir > 20, "gradePad cut-slope must excavate overlying uphill blocks to air, got " + excavatedAir);

        System.out.printf(Locale.ROOT,
                "EXHAUSTIVE[edge_fixes] cave_floor_penetrated=%d(ceil=%d) nether_lava_cols=%d placed_on_lava=%d gradepad_air_cut=%d%n",
                penetrated.groundY(), ceilingY, lavaCols, placedOnLava, excavatedAir);
    }

    private static BlockCoord findOpenCavernFloor(
            HeadlessMinecraft26World.DimensionView dim,
            int minX, int maxX, int minZ, int maxZ, int minY, int maxY
    ) {
        for (int x = minX; x <= maxX; x += 2) {
            for (int z = minZ; z <= maxZ; z += 2) {
                for (int y = minY; y <= maxY; y++) {
                    String floor = dim.getBlockId(new BlockCoord(x, y, z));
                    if (floor.equals("minecraft:air") || floor.equals("minecraft:cave_air")
                            || floor.equals("minecraft:lava") || floor.equals("minecraft:water")
                            || floor.equals("minecraft:fire")) {
                        continue;
                    }
                    boolean open = true;
                    for (int dy = 1; dy <= 7; dy++) {
                        String id = dim.getBlockId(new BlockCoord(x, y + dy, z));
                        if (!id.equals("minecraft:air") && !id.equals("minecraft:cave_air")) {
                            open = false;
                            break;
                        }
                    }
                    if (open) {
                        return new BlockCoord(x, y, z);
                    }
                }
            }
        }
        return null;
    }

    private static String callDomain(McpJsonRpcHandler handler, String domain, String action, String argsJson) {
        String wrapped = String.format(Locale.ROOT,
                "{\"domain\":\"%s\",\"action\":\"%s\",\"arguments\":%s}",
                domain, action, argsJson);
        return callTool(handler, "domain_call", wrapped);
    }

    private static String callTool(McpJsonRpcHandler handler, String name, String argsJson) {
        String req = String.format(Locale.ROOT,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"%s\",\"arguments\":%s}}",
                name, argsJson);
        return handler.handle(req);
    }

    private static JsonObject extractStructured(String rawJsonRpc) {
        JsonObject root = JsonParser.parseString(rawJsonRpc).getAsJsonObject();
        JsonObject result = root.getAsJsonObject("result");
        assertNotNull(result, "Expected JSON-RPC result in: " + rawJsonRpc);
        JsonObject sc = result.getAsJsonObject("structuredContent");
        assertNotNull(sc, "Expected structuredContent in: " + rawJsonRpc);
        return sc;
    }
}
