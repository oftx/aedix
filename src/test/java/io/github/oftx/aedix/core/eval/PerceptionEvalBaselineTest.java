package io.github.oftx.aedix.core.eval;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.oftx.aedix.core.AedixService;
import io.github.oftx.aedix.core.MainThreadDispatcher;
import io.github.oftx.aedix.core.config.AedixConfig;
import io.github.oftx.aedix.mcp.McpJsonRpcHandler;
import io.github.oftx.aedix.mcp.McpToolRegistry;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless A/B perception evaluation harness for Aedix.
 * Compares legacy raw-grid / full-points perception against semantic site analysis
 * and surface_only + cuboids compression across all 6 synthetic benchmark worlds.
 */
class PerceptionEvalBaselineTest {

    private record CompareRow(
            String scenario,
            int baseTerrainTok,
            int newTerrainTok,
            long newTerrainMs,
            int detectedManMade,
            int trueManMade,
            int detectedCliff,
            int detectedOverhang,
            int trueOverhang,
            int flatPatchCount,
            int baseScanTok,
            int newScanTok,
            long newScanMs,
            int cuboidEntries,
            int totalExposedBlocks,
            boolean baseTruncated,
            boolean newTruncated
    ) {}

    @Test
    void compareBaselineVsUpgradedPerceptionAcrossAllSyntheticWorlds() {
        List<CompareRow> rows = new ArrayList<>();

        for (SyntheticWorlds.Scenario sc : SyntheticWorlds.allScenarios()) {
            AedixService service = new AedixService(AedixConfig.defaults(), sc.world(), MainThreadDispatcher.direct());
            service.setSceneOrigin(sc.origin());
            McpJsonRpcHandler handler = new McpJsonRpcHandler(new McpToolRegistry(service));

            // 1A. Baseline world.get_site_terrain (raw grid only, no site analysis)
            String baseTerrainResp = handler.handle("""
                    {
                      "jsonrpc":"2.0","id":1,"method":"tools/call",
                      "params":{"name":"domain_call","arguments":{"domain":"world","action":"get_site_terrain","arguments":{
                        "center":[16,64,16],"radius":15,
                        "include_site_analysis":false,"include_raw_grid":true
                      }}}
                    }
                    """);

            // 1B. Upgraded world.get_site_terrain (semantic site analysis, compact mode without raw grid)
            long t0 = System.nanoTime();
            String newTerrainResp = handler.handle("""
                    {
                      "jsonrpc":"2.0","id":2,"method":"tools/call",
                      "params":{"name":"domain_call","arguments":{"domain":"world","action":"get_site_terrain","arguments":{
                        "center":[16,64,16],"radius":15,
                        "include_site_analysis":true,"include_raw_grid":false
                      }}}
                    }
                    """);
            long newTerrainMs = (System.nanoTime() - t0) / 1_000_000L;
            JsonObject newTerrainSc = extractStructuredContent(newTerrainResp);
            JsonObject analysis = newTerrainSc.getAsJsonObject("site_analysis");
            assertNotNull(analysis, "Expected site_analysis in upgraded get_site_terrain");

            int detManMade = analysis.get("man_made_columns").getAsInt();
            int detCliff = analysis.get("cliff_columns").getAsInt();
            int detOverhang = analysis.get("overhang_columns").getAsInt();
            int flatPatches = analysis.getAsJsonArray("flat_patches").size();

            // 2A. Baseline world.scan_world_blocks (full non-air points)
            String baseScanReq = String.format(Locale.ROOT, """
                    {
                      "jsonrpc":"2.0","id":3,"method":"tools/call",
                      "params":{"name":"domain_call","arguments":{"domain":"world","action":"scan_world_blocks","arguments":{
                        "min":[%d,%d,%d],"max":[%d,%d,%d],
                        "surface_only":false,"format":"points"
                      }}}
                    }
                    """,
                    sc.scanBox().min().x(), sc.scanBox().min().y(), sc.scanBox().min().z(),
                    sc.scanBox().max().x(), sc.scanBox().max().y(), sc.scanBox().max().z());
            String baseScanResp = handler.handle(baseScanReq);
            JsonObject baseScanSc = extractStructuredContent(baseScanResp);

            // 2B. Upgraded world.scan_world_blocks (surface_only + lossless cuboids)
            String newScanReq = String.format(Locale.ROOT, """
                    {
                      "jsonrpc":"2.0","id":4,"method":"tools/call",
                      "params":{"name":"domain_call","arguments":{"domain":"world","action":"scan_world_blocks","arguments":{
                        "min":[%d,%d,%d],"max":[%d,%d,%d],
                        "surface_only":true,"format":"cuboids"
                      }}}
                    }
                    """,
                    sc.scanBox().min().x(), sc.scanBox().min().y(), sc.scanBox().min().z(),
                    sc.scanBox().max().x(), sc.scanBox().max().y(), sc.scanBox().max().z());
            long s0 = System.nanoTime();
            String newScanResp = handler.handle(newScanReq);
            long newScanMs = (System.nanoTime() - s0) / 1_000_000L;
            JsonObject newScanSc = extractStructuredContent(newScanResp);

            // Verify lossless cuboid volume == total_matching_blocks!
            JsonArray cuboids = newScanSc.getAsJsonArray("cuboids");
            assertNotNull(cuboids, "Expected cuboids array");
            int expandedVolume = 0;
            for (JsonElement el : cuboids) {
                JsonArray c = el.getAsJsonArray();
                int vol = (c.get(3).getAsInt() - c.get(0).getAsInt() + 1)
                        * (c.get(4).getAsInt() - c.get(1).getAsInt() + 1)
                        * (c.get(5).getAsInt() - c.get(2).getAsInt() + 1);
                expandedVolume += vol;
            }
            int totalExposed = newScanSc.get("total_matching_blocks").getAsInt();
            assertEquals(totalExposed, expandedVolume,
                    "Cuboid encoding must be 100% lossless for scenario " + sc.name());
            assertFalse(newScanSc.get("truncated").getAsBoolean(),
                    "Upgraded surface_only+cuboids scan must not truncate for " + sc.name());

            rows.add(new CompareRow(
                    sc.name(),
                    estimateTokens(baseTerrainResp.length()),
                    estimateTokens(newTerrainResp.length()),
                    newTerrainMs,
                    detManMade,
                    sc.manMadeColumns(),
                    detCliff,
                    detOverhang,
                    sc.overhangHiddenColumns(),
                    flatPatches,
                    estimateTokens(baseScanResp.length()),
                    estimateTokens(newScanResp.length()),
                    newScanMs,
                    cuboids.size(),
                    totalExposed,
                    baseScanSc.get("truncated").getAsBoolean(),
                    newScanSc.get("truncated").getAsBoolean()
            ));
        }

        // Print crisp A/B comparison table
        StringBuilder sb = new StringBuilder();
        sb.append("\n=== AEDIX PERCEPTION A/B REPORT (Baseline -> Upgraded) ===\n");
        sb.append("| Scenario | terrain_tok (B->N) | terrain_ms | man_made (det/true) | overhang (det/true) | cliffs | scan_tok (B->N) | scan_ms | cuboids / exposed | truncated (B->N) |\n");
        sb.append("|---|---:|---:|---:|---:|---:|---:|---:|---:|:---:|\n");

        long sumBaseT = 0, sumNewT = 0, sumBaseS = 0, sumNewS = 0;
        int baseTrunc = 0, newTrunc = 0;
        for (CompareRow r : rows) {
            sumBaseT += r.baseTerrainTok();
            sumNewT += r.newTerrainTok();
            sumBaseS += r.baseScanTok();
            sumNewS += r.newScanTok();
            if (r.baseTruncated()) baseTrunc++;
            if (r.newTruncated()) newTrunc++;
            sb.append(String.format(Locale.ROOT,
                    "| %s | %d -> %d | %d | %d / %d | %d / %d | %d | %d -> %d | %d | %d / %d | %s -> %s |\n",
                    r.scenario(),
                    r.baseTerrainTok(), r.newTerrainTok(), r.newTerrainMs(),
                    r.detectedManMade(), r.trueManMade(),
                    r.detectedOverhang(), r.trueOverhang(),
                    r.detectedCliff(),
                    r.baseScanTok(), r.newScanTok(), r.newScanMs(),
                    r.cuboidEntries(), r.totalExposedBlocks(),
                    r.baseTruncated() ? "YES" : "NO",
                    r.newTruncated() ? "YES" : "NO"));
        }
        double terrainDrop = 100.0 * (sumBaseT - sumNewT) / sumBaseT;
        double scanDrop = 100.0 * (sumBaseS - sumNewS) / sumBaseS;
        sb.append(String.format(Locale.ROOT,
                "SUMMARY: avg_terrain_tok %d -> %d (-%.1f%%) | avg_scan_tok %d -> %d (-%.1f%%) | truncated %d/6 -> %d/6\n",
                sumBaseT / rows.size(), sumNewT / rows.size(), terrainDrop,
                sumBaseS / rows.size(), sumNewS / rows.size(), scanDrop,
                baseTrunc, newTrunc));
        System.out.println(sb);

        // Merge-gate assertions: verify material improvement and semantic detection
        assertTrue(terrainDrop >= 50.0, "Expected >=50% terrain token reduction, got " + terrainDrop);
        assertTrue(scanDrop >= 85.0, "Expected >=85% scan token reduction, got " + scanDrop);
        assertEquals(0, newTrunc, "Expected 0 truncated scans");

        // Verify semantic detection accuracy and zero false positives on key scenarios
        CompareRow flat = rows.stream().filter(r -> r.scenario().equals("flat_meadow")).findFirst().orElseThrow();
        assertEquals(0, flat.detectedOverhang(), "flat_meadow must have 0 overhang false positives");
        assertEquals(0, flat.detectedManMade(), "flat_meadow must have 0 man-made false positives");
        CompareRow existing = rows.stream().filter(r -> r.scenario().equals("existing_build")).findFirst().orElseThrow();
        assertEquals(160, existing.detectedManMade(), "Should detect exact 160 cottage & garden wall columns");
        CompareRow overhang = rows.stream().filter(r -> r.scenario().equals("overhang_cave")).findFirst().orElseThrow();
        assertTrue(overhang.detectedOverhang() >= 250, "Should detect hidden overhang cave columns");
        CompareRow slope = rows.stream().filter(r -> r.scenario().equals("steep_slope")).findFirst().orElseThrow();
        assertTrue(slope.detectedCliff() >= 50, "Should detect steep cliff columns");
    }

    private static JsonObject extractStructuredContent(String rawJsonRpc) {
        JsonObject root = JsonParser.parseString(rawJsonRpc).getAsJsonObject();
        JsonObject result = root.getAsJsonObject("result");
        assertNotNull(result, "Expected JSON-RPC result in: " + rawJsonRpc);
        JsonObject sc = result.getAsJsonObject("structuredContent");
        assertNotNull(sc, "Expected structuredContent in: " + rawJsonRpc);
        return sc;
    }

    private static int estimateTokens(int chars) {
        return (chars + 3) / 4;
    }
}
