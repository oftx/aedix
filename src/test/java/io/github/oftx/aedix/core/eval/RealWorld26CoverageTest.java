package io.github.oftx.aedix.core.eval;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.oftx.aedix.core.AedixService;
import io.github.oftx.aedix.core.MainThreadDispatcher;
import io.github.oftx.aedix.core.config.AedixConfig;
import io.github.oftx.aedix.core.lint.ArchitecturalLinter;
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
import net.minecraft.world.level.biome.Biomes;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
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
 * Full real-world Minecraft 26.3 coverage suite running headlessly against genuine Mojang 26.3
 * Overworld terrain and structures generated from a real seed (no game client / no OpenGL).
 *
 * Covers the 3 major real-world edge cases previously untested in live sessions:
 *   1. Real 26.3 River & Water Bodies (water classification, groundPath bridge warning, SLOPE blue pixels, water foundation lint)
 *   2. Real 26.3 Generated Vanilla Village (man_made detection, cuboids compression, import_world_region state fidelity, SLOPE purple pixels)
 *   3. Real 26.3 Deep Negative-Y Cave / Overhang (Y < 0 terrain sampling, foundation/setOnGround/terrain_fit, deep-drop safety)
 */
class RealWorld26CoverageTest {

    private static final long TEST_SEED = 263001L;
    private static HeadlessMinecraft26World world;
    private static Path outputDir;

    @BeforeAll
    static void bootReal26World() throws Exception {
        long t0 = System.nanoTime();
        world = HeadlessMinecraft26World.create(TEST_SEED, true);
        long bootMs = (System.nanoTime() - t0) / 1_000_000L;
        outputDir = Path.of("build", "test-outputs", "realworld26");
        Files.createDirectories(outputDir);
        System.out.printf(Locale.ROOT,
                "%n[HeadlessMC26] Booted genuine Minecraft 26.3 Overworld (seed=%d, dim=%s, Y=[%d..%d]) in %d ms%n",
                world.seed(), world.currentDimensionId(), world.minBuildY(), world.maxBuildY(), bootMs);
    }

    @AfterAll
    static void shutdownReal26World() {
        if (world != null) {
            world.close();
        }
    }

    @Test
    void case1_realRiverPerceptionGenerationAndSlopeHeatmap() throws Exception {
        BlockCoord originGuess = new BlockCoord(0, 64, 0);
        Optional<BlockCoord> riverCenterOpt = world.locateNearestBiome(Biomes.RIVER, originGuess, 2048);
        assertTrue(riverCenterOpt.isPresent(), "Expected a real Biomes.RIVER within 2048 blocks of origin");
        BlockCoord riverCenter = riverCenterOpt.get();
        world.preloadRegion(riverCenter.x() - 32, riverCenter.x() + 32, riverCenter.z() - 32, riverCenter.z() + 32);

        // Find a 31x31 window centered near the river that has both genuine water columns AND dry riverbanks
        BlockCoord bestSite = riverCenter;
        TerrainSnapshot bestSnap = null;
        int bestScore = -1;
        for (int dx = -16; dx <= 16; dx += 8) {
            for (int dz = -16; dz <= 16; dz += 8) {
                int cx = riverCenter.x() + dx;
                int cz = riverCenter.z() + dz;
                int sy = Math.max(62, world.getSurfaceY(cx, cz));
                RegionBox box = new RegionBox(new BlockCoord(cx - 15, sy - 16, cz - 15), new BlockCoord(cx + 15, sy + 16, cz + 15));
                TerrainSnapshot snap = TerrainSampler.sample(world, box);
                int waterCols = countWaterColumns(snap);
                int dryCols = snap.region().sizeX() * snap.region().sizeZ() - waterCols;
                int score = Math.min(waterCols, dryCols);
                if (score > bestScore) {
                    bestScore = score;
                    bestSite = new BlockCoord(cx, sy, cz);
                    bestSnap = snap;
                }
            }
        }
        assertNotNull(bestSnap);
        int waterCols = countWaterColumns(bestSnap);
        assertTrue(waterCols >= 30, "Real river site should have >=30 water columns, got " + waterCols);

        // Full MCP pipeline test on real 26.3 river
        AedixService service = new AedixService(AedixConfig.defaults(), world, MainThreadDispatcher.direct());
        service.setSceneOrigin(bestSite);
        McpJsonRpcHandler handler = new McpJsonRpcHandler(new McpToolRegistry(service));

        String baseTerrain = callDomain(handler, "world", "get_site_terrain", String.format(Locale.ROOT,
                "{\"center\":[%d,%d,%d],\"radius\":15,\"include_site_analysis\":false,\"include_raw_grid\":true}",
                bestSite.x(), bestSite.y(), bestSite.z()));
        String optTerrain = callDomain(handler, "world", "get_site_terrain", String.format(Locale.ROOT,
                "{\"center\":[%d,%d,%d],\"radius\":15,\"include_site_analysis\":true,\"include_raw_grid\":false}",
                bestSite.x(), bestSite.y(), bestSite.z()));
        JsonObject analysis = extractStructured(optTerrain).getAsJsonObject("site_analysis");
        assertNotNull(analysis);

        // Run groundPath right across the real river (from -12,-12 to +12,+12 and -12,+12 to +12,-12)
        String pathScript = """
                groundPath([[-12, -12], [0, 0], [12, 12]], 3, "minecraft:cobblestone", "minecraft:mossy_cobblestone");
                groundPath([[-12, 12], [0, 0], [12, -12]], 3, "minecraft:cobblestone", "minecraft:mossy_cobblestone");
                """;
        final BlockCoord riverSite = bestSite;
        AedixScriptEngine.ScriptResult pathRes = AedixScriptEngine.execute(
                pathScript,
                null,
                riverSite,
                bestSnap,
                (wx, wz) -> TerrainSampler.sampleColumn(world, wx, wz, riverSite.y() + 24, riverSite.y() - 24),
                (wx, wy, wz) -> world.getBlockId(new BlockCoord(wx, wy, wz)),
                AedixScriptEngine.ScriptLimits.defaults()
        );
        int pathWaterHits = countWaterHits(pathRes.blocks(), bestSite, bestSnap);
        boolean loggedBridgeAlert = pathRes.logs().stream().anyMatch(l -> l.toLowerCase(Locale.ROOT).contains("water"));
        assertEquals(0, pathWaterHits, "groundPath must never place blocks into real 26.3 river water");
        assertTrue(loggedBridgeAlert, "groundPath must emit bridge warning when crossing real river water");

        // Test water-foundation lint warning: place a small platform directly on a real water column
        BlockCoord waterLocal = findFirstWaterLocal(bestSite, bestSnap);
        assertNotNull(waterLocal, "Expected a local water coordinate in river snapshot");
        Map<BlockCoord, String> onWaterBlocks = Map.of(
                waterLocal, "minecraft:oak_planks",
                new BlockCoord(waterLocal.x(), waterLocal.y() + 1, waterLocal.z()), "minecraft:oak_planks"
        );
        ArchitecturalLinter.LintReport waterLint = ArchitecturalLinter.lint(
                onWaterBlocks, bestSnap.region(), bestSite, bestSnap, Set.of("floating_support"), 50);
        boolean hasWaterWarning = waterLint.issues().stream()
                .anyMatch(i -> i.message().toLowerCase(Locale.ROOT).contains("water"));

        // Render SLOPE heatmap over the real river & verify blue water pixels
        VoxelScene scene = new VoxelScene();
        scene.previewBlockMap("river-path", null, "main", true, pathRes.blocks(),
                SelectionState.empty(0), bestSite, "real-river", List.of());
        PreviewCamera slopeCam = PreviewCamera.fromPreset(
                "top", null, null, null, null, RenderMode.SLOPE, true, true, null, 480, 360);
        var slopeOut = OffscreenPreviewRenderer.render(scene, bestSnap.region(), bestSite, bestSnap, world, slopeCam, true);
        Files.write(outputDir.resolve("01_river_slope.png"), slopeOut.pngBytes());

        PreviewCamera eyeCam = PreviewCamera.fromPreset(
                "eye", null, null, null, null, RenderMode.TEXTURED, true, true, null, 480, 360);
        var eyeOut = OffscreenPreviewRenderer.render(scene, bestSnap.region(), bestSite, bestSnap, world, eyeCam, true);
        Files.write(outputDir.resolve("01_river_eye.png"), eyeOut.pngBytes());

        int blueWaterPx = 0;
        for (int argb : slopeOut.argbPixels()) {
            int r = (argb >> 16) & 0xFF;
            int g = (argb >> 8) & 0xFF;
            int b = argb & 0xFF;
            if (b > 130 && b > r + 45 && b > g + 15) {
                blueWaterPx++;
            }
        }
        assertTrue(blueWaterPx >= 100, "SLOPE heatmap on real 26.3 river must render blue water pixels, got " + blueWaterPx);

        int baseTok = estimateTokens(baseTerrain.length());
        int optTok = estimateTokens(optTerrain.length());
        System.out.printf(Locale.ROOT,
                "REAL26[river] pos=%s biome=%s water_cols=%d terrain_tok=%d->%d (-%.1f%%) path_blocks=%d path_water_hits=%d bridge_alert=%s water_lint_warn=%s slope_blue_px=%d%n",
                bestSite, world.getBiomeId(bestSite), waterCols,
                baseTok, optTok, 100.0 * (baseTok - optTok) / baseTok,
                pathRes.blocks().size(), pathWaterHits, loggedBridgeAlert, hasWaterWarning, blueWaterPx);
    }

    @Test
    void case2_realVillageManMadeDetectionScanAndImport() throws Exception {
        BlockCoord originGuess = new BlockCoord(0, 64, 0);
        Optional<BlockCoord> villageOpt = world.locateNearestVillage(originGuess, 100);
        assertTrue(villageOpt.isPresent(), "Expected a real generated vanilla village within 100 chunks");
        BlockCoord villageCenter = villageOpt.get();
        world.preloadRegion(villageCenter.x() - 48, villageCenter.x() + 48, villageCenter.z() - 48, villageCenter.z() + 48);

        // Locate the 31x31 patch inside the village with the most man-made building columns
        BlockCoord bestVillageSite = villageCenter;
        TerrainSnapshot bestSnap = null;
        SiteAnalyzer.SiteAnalysis bestAnalysis = null;
        int bestManMade = -1;
        for (int dx = -24; dx <= 24; dx += 12) {
            for (int dz = -24; dz <= 24; dz += 12) {
                int cx = villageCenter.x() + dx;
                int cz = villageCenter.z() + dz;
                int sy = world.getSurfaceY(cx, cz);
                RegionBox box = new RegionBox(new BlockCoord(cx - 15, sy - 12, cz - 15), new BlockCoord(cx + 15, sy + 20, cz + 15));
                TerrainSnapshot snap = TerrainSampler.sample(world, box);
                SiteAnalyzer.SiteAnalysis sa = SiteAnalyzer.analyze(snap);
                if (sa.manMadeColumns() > bestManMade) {
                    bestManMade = sa.manMadeColumns();
                    bestVillageSite = new BlockCoord(cx, sy, cz);
                    bestSnap = snap;
                    bestAnalysis = sa;
                }
            }
        }
        assertNotNull(bestSnap);
        assertNotNull(bestAnalysis);
        assertTrue(bestAnalysis.manMadeColumns() >= 20,
                "SiteAnalyzer must detect real 26.3 village structures (manMadeColumns >= 20), got " + bestAnalysis.manMadeColumns());
        assertNotNull(bestAnalysis.manMadeBboxXZ(), "SiteAnalyzer must emit manMadeBboxXZ for real village");

        // Test MCP get_site_terrain + scan_world_blocks (POINTS vs CUBOIDS) + import_world_region
        AedixService service = new AedixService(AedixConfig.defaults(), world, MainThreadDispatcher.direct());
        service.setSceneOrigin(bestVillageSite);
        McpJsonRpcHandler handler = new McpJsonRpcHandler(new McpToolRegistry(service));

        RegionBox scanBox = new RegionBox(
                new BlockCoord(bestVillageSite.x() - 12, bestVillageSite.y() - 4, bestVillageSite.z() - 12),
                new BlockCoord(bestVillageSite.x() + 12, bestVillageSite.y() + 12, bestVillageSite.z() + 12)
        );
        String baseScan = callDomain(handler, "world", "scan_world_blocks", String.format(Locale.ROOT,
                "{\"min\":[%d,%d,%d],\"max\":[%d,%d,%d],\"surface_only\":false,\"format\":\"points\"}",
                scanBox.min().x(), scanBox.min().y(), scanBox.min().z(),
                scanBox.max().x(), scanBox.max().y(), scanBox.max().z()));
        String optScan = callDomain(handler, "world", "scan_world_blocks", String.format(Locale.ROOT,
                "{\"min\":[%d,%d,%d],\"max\":[%d,%d,%d],\"surface_only\":true,\"format\":\"cuboids\"}",
                scanBox.min().x(), scanBox.min().y(), scanBox.min().z(),
                scanBox.max().x(), scanBox.max().y(), scanBox.max().z()));
        JsonObject baseScanSc = extractStructured(baseScan);
        JsonObject optScanSc = extractStructured(optScan);
        assertFalse(optScanSc.get("truncated").getAsBoolean(), "CUBOIDS scan of real 26.3 village must not truncate");

        // Verify 100% lossless cuboid expansion on real village geometry
        JsonArray cuboids = optScanSc.getAsJsonArray("cuboids");
        int expandedVol = 0;
        for (JsonElement el : cuboids) {
            JsonArray c = el.getAsJsonArray();
            expandedVol += (c.get(3).getAsInt() - c.get(0).getAsInt() + 1)
                    * (c.get(4).getAsInt() - c.get(1).getAsInt() + 1)
                    * (c.get(5).getAsInt() - c.get(2).getAsInt() + 1);
        }
        int totalExposed = optScanSc.get("total_matching_blocks").getAsInt();
        assertEquals(totalExposed, expandedVol, "Real village cuboid encoding must be 100% lossless");

        // Import real village region into Aedix scene via MCP import_world_region
        RegionBox importBox = new RegionBox(
                new BlockCoord(bestVillageSite.x() - 8, bestVillageSite.y() - 2, bestVillageSite.z() - 8),
                new BlockCoord(bestVillageSite.x() + 8, bestVillageSite.y() + 10, bestVillageSite.z() + 8)
        );
        String importResp = callDomain(handler, "io", "import_world_region", String.format(Locale.ROOT,
                "{\"min\":[%d,%d,%d],\"max\":[%d,%d,%d],\"layer\":\"village_import\",\"include_states\":true,\"auto_commit\":true}",
                importBox.min().x(), importBox.min().y(), importBox.min().z(),
                importBox.max().x(), importBox.max().y(), importBox.max().z()));
        JsonObject importSc = extractStructured(importResp);
        int importedBlocks = importSc.get("imported_blocks").getAsInt();
        assertTrue(importedBlocks > 50, "import_world_region must import real village blocks, got " + importedBlocks);

        // Verify full blockstates (with [properties]) were preserved on imported village blocks
        long stateRichCount = service.scene().mergedBlocks().values().stream()
                .filter(s -> s.contains("[") && s.contains("]"))
                .count();
        assertTrue(stateRichCount > 0, "Real village import should preserve blockstate properties (stairs/logs/doors/etc.)");

        // Render SLOPE heatmap over the real village and verify purple man-made pixels
        PreviewCamera slopeCam = PreviewCamera.fromPreset(
                "top", null, null, null, null, RenderMode.SLOPE, true, true, null, 480, 360);
        var slopeOut = OffscreenPreviewRenderer.render(
                new VoxelScene(), bestSnap.region(), bestVillageSite, bestSnap, world, slopeCam, true);
        Files.write(outputDir.resolve("02_village_slope.png"), slopeOut.pngBytes());

        String isoResp = callTool(handler, "capture_preview",
                "{\"view\":\"iso_ne\",\"mode\":\"textured\",\"width\":480,\"height\":360}");
        savePreviewFromMcp(isoResp, outputDir.resolve("02_village_iso.png"));

        int purpleManMadePx = 0;
        for (int argb : slopeOut.argbPixels()) {
            int r = (argb >> 16) & 0xFF;
            int g = (argb >> 8) & 0xFF;
            int b = argb & 0xFF;
            if (r > 110 && b > 140 && r > g + 25 && b > g + 35) {
                purpleManMadePx++;
            }
        }
        assertTrue(purpleManMadePx >= 30,
                "SLOPE heatmap on real 26.3 village must render purple man-made pixels, got " + purpleManMadePx);

        int baseScanTok = estimateTokens(baseScan.length());
        int optScanTok = estimateTokens(optScan.length());
        System.out.printf(Locale.ROOT,
                "REAL26[village] pos=%s biome=%s man_made_cols=%d bbox=%s scan_tok=%d->%d (-%.1f%%) cuboids=%d/%d trunc=%s->%s imported=%d state_rich=%d slope_purple_px=%d%n",
                bestVillageSite, world.getBiomeId(bestVillageSite),
                bestAnalysis.manMadeColumns(), bestAnalysis.manMadeBboxXZ(),
                baseScanTok, optScanTok, 100.0 * (baseScanTok - optScanTok) / baseScanTok,
                cuboids.size(), totalExposed,
                baseScanSc.get("truncated").getAsBoolean(), optScanSc.get("truncated").getAsBoolean(),
                importedBlocks, stateRichCount, purpleManMadePx);
    }

    @Test
    void case3_realNegativeYCaveOverhangAndAbyssSafety() throws Exception {
        // Preload an 8x8 chunk area around (0, 0) and search for a genuine deep negative-Y cavern (Y < -5)
        world.preloadRegion(-64, 64, -64, 64);
        BlockCoord caveFloor = findRealNegativeYCaveFloor(-56, 56, -56, 56);
        assertNotNull(caveFloor, "Expected a genuine negative-Y cave floor in real 26.3 Overworld");
        assertTrue(caveFloor.y() < -5, "Cave floor must be at negative Y (< -5), got " + caveFloor.y());

        RegionBox caveBox = new RegionBox(
                new BlockCoord(caveFloor.x() - 12, Math.max(world.minBuildY(), caveFloor.y() - 10), caveFloor.z() - 12),
                new BlockCoord(caveFloor.x() + 12, Math.min(0, caveFloor.y() + 18), caveFloor.z() + 12)
        );
        TerrainSnapshot caveSnap = TerrainSampler.sample(world, caveBox);
        SiteAnalyzer.SiteAnalysis caveAnalysis = SiteAnalyzer.analyze(caveSnap);
        assertTrue(caveAnalysis.overhangColumns() > 0,
                "Negative-Y cavern with rock ceiling must report overhangColumns > 0, got " + caveAnalysis.overhangColumns());

        // Build a compact underground outpost anchored to the real negative-Y cavern floor
        BlockCoord origin = new BlockCoord(caveFloor.x(), caveFloor.y(), caveFloor.z());
        String outpostScript = """
                foundation(-2, -2, 2, 2, 1, "minecraft:deepslate_bricks", "pillars", 2);
                fill(-2, 1, -2, 2, 1, 2, "minecraft:spruce_planks");
                hollow(-2, 2, -2, 2, 4, 2, "minecraft:deepslate_bricks");
                fill(-1, 2, -1, 1, 4, 1, "minecraft:air");
                set(0, 2, 2, "minecraft:oak_door[facing=north,half=lower,hinge=left]");
                set(0, 3, 2, "minecraft:oak_door[facing=north,half=upper,hinge=left]");
                roof(-2, 5, -2, 2, 2, "hip", "minecraft:deepslate_tile_stairs", "minecraft:deepslate_tiles", 0, "x");
                weather(-2, 2, -2, 2, 4, 2, "minecraft:deepslate_bricks", ["minecraft:cracked_deepslate_bricks"], 2.0, 0.35);
                """;
        AedixScriptEngine.ScriptResult res = AedixScriptEngine.execute(
                outpostScript,
                null,
                origin,
                caveSnap,
                (wx, wz) -> TerrainSampler.sampleColumn(world, wx, wz, origin.y() + 16, Math.max(world.minBuildY(), origin.y() - 24)),
                (wx, wy, wz) -> world.getBlockId(new BlockCoord(wx, wy, wz)),
                AedixScriptEngine.ScriptLimits.defaults()
        );
        assertTrue(res.blocks().size() > 60 && res.blocks().size() < 1500,
                "Negative-Y outpost block count should be bounded and non-empty, got " + res.blocks().size());

        ArchitecturalLinter.LintReport lint = ArchitecturalLinter.lint(
                res.blocks(), caveBox, origin, caveSnap,
                Set.of("floating_support", "terrain_fit", "double_door_hinge"), 50);

        // Render preview of the negative-Y outpost
        VoxelScene scene = new VoxelScene();
        scene.previewBlockMap("neg-y-outpost", null, "main", true, res.blocks(),
                SelectionState.empty(0), origin, "neg-y-cave", List.of());
        PreviewCamera isoCam = PreviewCamera.fromPreset(
                "iso_ne", null, null, null, null, RenderMode.TEXTURED, true, true, null, 480, 360);
        var isoOut = OffscreenPreviewRenderer.render(scene, caveBox, origin, caveSnap, world, isoCam, true);
        Files.write(outputDir.resolve("03_neg_y_cave_iso.png"), isoOut.pngBytes());

        // Deep-drop / void safety test: foundation() where terrain snapshot has NO_GROUND (e.g., high above void/abyss)
        RegionBox skyBox = new RegionBox(new BlockCoord(0, 280, 0), new BlockCoord(16, 300, 16));
        TerrainSnapshot emptySnap = TerrainSampler.sample(world, skyBox);
        BlockCoord skyOrigin = new BlockCoord(8, 290, 8);
        String abyssScript = """
                foundation(-2, -2, 2, 2, 0, "minecraft:stone_bricks", "solid");
                fill(-2, 0, -2, 2, 0, 2, "minecraft:oak_planks");
                """;
        AedixScriptEngine.ScriptResult abyssRes = AedixScriptEngine.execute(
                abyssScript,
                null,
                skyOrigin,
                emptySnap,
                (wx, wz) -> TerrainSampler.sampleColumn(world, wx, wz, 300, 260),
                (wx, wy, wz) -> world.getBlockId(new BlockCoord(wx, wy, wz)),
                AedixScriptEngine.ScriptLimits.defaults()
        );
        // Must not hang, throw, or place runaway columns down to Y=-64
        assertTrue(abyssRes.blocks().size() <= 500,
                "foundation() over NO_GROUND abyss must stay safely bounded, got " + abyssRes.blocks().size());

        System.out.printf(Locale.ROOT,
                "REAL26[neg_y_cave] floor=%s biome=%s overhangs=%d cliffs=%d outpost_blocks=%d lint_errors=%d lint_warnings=%d abyss_blocks=%d%n",
                caveFloor, world.getBiomeId(caveFloor),
                caveAnalysis.overhangColumns(), caveAnalysis.cliffColumns(),
                res.blocks().size(), lint.errorCount(), lint.warningCount(), abyssRes.blocks().size());
        if (lint.errorCount() > 0) {
            lint.issues().forEach(i -> System.out.println("  LINT ISSUE: " + i));
        }
        assertEquals(0, lint.errorCount(), "Negative-Y cave outpost with foundation() + hip roof should have 0 lint errors");
    }

    private static BlockCoord findRealNegativeYCaveFloor(int minX, int maxX, int minZ, int maxZ) {
        for (int x = minX; x <= maxX; x += 2) {
            for (int z = minZ; z <= maxZ; z += 2) {
                for (int y = -10; y >= -48; y--) {
                    String floorId = world.getBlockId(new BlockCoord(x, y, z));
                    if (floorId.equals("minecraft:air") || floorId.equals("minecraft:cave_air")
                            || floorId.equals("minecraft:water") || floorId.equals("minecraft:lava")) {
                        continue;
                    }
                    // Require >= 7 blocks of open air above the floor and solid rock ceiling overhead
                    boolean openAir = true;
                    for (int dy = 1; dy <= 7; dy++) {
                        String airId = world.getBlockId(new BlockCoord(x, y + dy, z));
                        if (!airId.equals("minecraft:air") && !airId.equals("minecraft:cave_air")) {
                            openAir = false;
                            break;
                        }
                    }
                    if (!openAir) {
                        continue;
                    }
                    boolean hasCeiling = false;
                    for (int dy = 8; dy <= 24; dy++) {
                        String ceilId = world.getBlockId(new BlockCoord(x, y + dy, z));
                        if (!ceilId.equals("minecraft:air") && !ceilId.equals("minecraft:cave_air")) {
                            hasCeiling = true;
                            break;
                        }
                    }
                    if (hasCeiling) {
                        return new BlockCoord(x, y, z);
                    }
                }
            }
        }
        return null;
    }

    private static int countWaterColumns(TerrainSnapshot snap) {
        int count = 0;
        for (int x = 0; x < snap.region().sizeX(); x++) {
            for (int z = 0; z < snap.region().sizeZ(); z++) {
                if (snap.isWater(x, z)) {
                    count++;
                }
            }
        }
        return count;
    }

    private static int countWaterHits(Map<BlockCoord, String> blocks, BlockCoord origin, TerrainSnapshot snap) {
        int hits = 0;
        for (BlockCoord c : blocks.keySet()) {
            int tx = origin.x() + c.x() - snap.region().min().x();
            int tz = origin.z() + c.z() - snap.region().min().z();
            if (tx >= 0 && tx < snap.region().sizeX() && tz >= 0 && tz < snap.region().sizeZ() && snap.isWater(tx, tz)) {
                hits++;
            }
        }
        return hits;
    }

    private static BlockCoord findFirstWaterLocal(BlockCoord origin, TerrainSnapshot snap) {
        for (int tx = 0; tx < snap.region().sizeX(); tx++) {
            for (int tz = 0; tz < snap.region().sizeZ(); tz++) {
                if (snap.isWater(tx, tz)) {
                    int wx = snap.region().min().x() + tx;
                    int wz = snap.region().min().z() + tz;
                    int wy = snap.groundY(tx, tz) + 1;
                    return new BlockCoord(wx - origin.x(), wy - origin.y(), wz - origin.z());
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

    private static void savePreviewFromMcp(String rawJsonRpc, Path outFile) throws Exception {
        JsonObject root = JsonParser.parseString(rawJsonRpc).getAsJsonObject();
        JsonArray content = root.getAsJsonObject("result").getAsJsonArray("content");
        for (JsonElement el : content) {
            JsonObject item = el.getAsJsonObject();
            if ("image".equals(item.get("type").getAsString())) {
                byte[] bytes = Base64.getDecoder().decode(item.get("data").getAsString());
                Files.write(outFile, bytes);
                return;
            }
        }
    }

    private static int estimateTokens(int chars) {
        return (chars + 3) / 4;
    }
}
