package io.github.oftx.aedix.mcp;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.oftx.aedix.core.AedixService;
import io.github.oftx.aedix.core.MainThreadDispatcher;
import io.github.oftx.aedix.core.build.FillVolumeCoalescer.BuildVolume;
import io.github.oftx.aedix.core.config.AedixConfig;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.world.WorldBuilder;
import io.github.oftx.aedix.world.WorldReader;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpJsonRpcHandlerTest {

    @Test
    void handlesInitializeToolsAndEndToEndBuildFlow() {
        WorldReader fakeWorld = new WorldReader() {
            @Override public boolean isWorldLoaded() { return true; }
            @Override public String currentDimensionId() { return "minecraft:overworld"; }
            @Override public int minBuildY() { return -64; }
            @Override public int maxBuildY() { return 319; }
            @Override public String getBlockId(BlockCoord coord) { return coord.y() <= 64 ? "minecraft:grass_block" : "minecraft:air"; }
            @Override public String getBlockStateString(BlockCoord coord) { return getBlockId(coord); }
        };

        AedixService service = new AedixService(AedixConfig.defaults(), fakeWorld, MainThreadDispatcher.direct());
        service.selection().setPos1(new BlockCoord(0, 64, 0));
        service.selection().setPos2(new BlockCoord(7, 71, 7));

        McpJsonRpcHandler handler = new McpJsonRpcHandler(new McpToolRegistry(service));

        // 1. initialize
        JsonObject initResp = parse(handler.handle("""
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}
                """));
        assertEquals("aedix", initResp.getAsJsonObject("result").getAsJsonObject("serverInfo").get("name").getAsString());
        assertEquals(1, initResp.getAsJsonObject("result")
                .getAsJsonObject("capabilities")
                .getAsJsonObject("experimental")
                .getAsJsonObject("aedixWorkflow")
                .get("version").getAsInt());

        // 2. notification returns null (HTTP 202)
        assertNull(handler.handle("""
                {"jsonrpc":"2.0","method":"notifications/initialized"}
                """));

        // 3. tools/list (16 core incl. set_scene_origin, scan_world_blocks & fill_world_box + 2 progressive domain tools + capture_preview + imports)
        JsonObject listResp = parse(handler.handle("""
                {"jsonrpc":"2.0","id":2,"method":"tools/list"}
                """));
        assertEquals(21, listResp.getAsJsonObject("result").getAsJsonArray("tools").size());

        // 4. preview_voxel_ops -> commit_preview -> get_op_receipt
        JsonObject previewResp = parse(handler.handle("""
                {
                  "jsonrpc":"2.0",
                  "id":3,
                  "method":"tools/call",
                  "params":{
                    "name":"preview_voxel_ops",
                    "arguments":{
                      "op_id":"smoke-op-1",
                      "expected_revision":0,
                      "layer_id":"base",
                      "ops":[{"type":"hollow_box","from":[0,1,0],"to":[3,3,3],"block":"minecraft:stone_bricks"}]
                    }
                  }
                }
                """));
        JsonObject previewResult = previewResp.getAsJsonObject("result");
        assertFalse(previewResult.get("isError").getAsBoolean());
        String previewId = previewResult.getAsJsonObject("structuredContent").get("preview_id").getAsString();

        JsonObject commitResp = parse(handler.handle("""
                {
                  "jsonrpc":"2.0",
                  "id":4,
                  "method":"tools/call",
                  "params":{
                    "name":"commit_preview",
                    "arguments":{"op_id":"smoke-op-2","preview_id":"%s","expected_revision":0}
                  }
                }
                """.formatted(previewId)));
        JsonObject commitContent = commitResp.getAsJsonObject("result").getAsJsonObject("structuredContent");
        assertTrue(commitContent.get("committed").getAsBoolean());
        assertEquals(1, commitContent.get("scene_revision").getAsInt());

        // 5. resources/read
        JsonObject resResp = parse(handler.handle("""
                {"jsonrpc":"2.0","id":5,"method":"resources/read","params":{"uri":"aedix://scene/summary"}}
                """));
        assertTrue(resResp.getAsJsonObject("result").getAsJsonArray("contents").get(0)
                .getAsJsonObject().get("text").getAsString().contains("\"scene_revision\":1"));
    }

    @Test
    void exercisesAllPhase4DomainsViaProgressiveTools() {
        WorldReader fakeWorld = new WorldReader() {
            @Override public boolean isWorldLoaded() { return true; }
            @Override public String currentDimensionId() { return "minecraft:overworld"; }
            @Override public int minBuildY() { return -64; }
            @Override public int maxBuildY() { return 319; }
            @Override public String getBlockId(BlockCoord coord) { return coord.y() <= 64 ? "minecraft:grass_block" : "minecraft:air"; }
            @Override public String getBlockStateString(BlockCoord coord) { return getBlockId(coord); }
        };

        AedixService service = new AedixService(AedixConfig.defaults(), fakeWorld, MainThreadDispatcher.direct());
        service.selection().setPos1(new BlockCoord(0, 64, 0));
        service.selection().setPos2(new BlockCoord(11, 75, 11));
        McpJsonRpcHandler handler = new McpJsonRpcHandler(new McpToolRegistry(service));

        // 1. domain_describe (all)
        JsonObject descAll = parse(handler.handle("""
                {"jsonrpc":"2.0","id":10,"method":"tools/call","params":{"name":"domain_describe","arguments":{}}}
                """));
        assertEquals(4, descAll.getAsJsonObject("result").getAsJsonObject("structuredContent").getAsJsonArray("domains").size());

        // 2. palette.gradient
        JsonObject gradResp = parse(handler.handle("""
                {
                  "jsonrpc":"2.0","id":11,"method":"tools/call",
                  "params":{"name":"domain_call","arguments":{"domain":"palette","action":"gradient","arguments":{"from_block":"minecraft:deepslate_bricks","to_block":"minecraft:calcite","steps":4}}}
                }
                """));
        assertEquals(4, gradResp.getAsJsonObject("result").getAsJsonObject("structuredContent").getAsJsonArray("blocks").size());

        // 3. script.run_script -> commit_preview
        JsonObject scriptResp = parse(handler.handle("""
                {
                  "jsonrpc":"2.0","id":12,"method":"tools/call",
                  "params":{
                    "name":"domain_call",
                    "arguments":{
                      "domain":"script",
                      "action":"run_script",
                      "arguments":{
                        "op_id":"p4-script-1",
                        "layer_id":"cabin",
                        "auto_connect":false,
                        "script":"let gy = groundY(2,2); hollow(1, gy, 1, 5, gy+4, 5, 'minecraft:oak_planks'); fill(1, gy, 1, 5, gy, 5, 'minecraft:stone_bricks'); set(3, gy+1, 5, 'minecraft:oak_door[facing=south,half=lower]'); clear(3, gy+2, 5);"
                      }
                    }
                  }
                }
                """));
        assertFalse(scriptResp.getAsJsonObject("result").get("isError").getAsBoolean());
        String previewId = scriptResp.getAsJsonObject("result").getAsJsonObject("structuredContent").get("preview_id").getAsString();

        handler.handle("""
                {"jsonrpc":"2.0","id":13,"method":"tools/call","params":{"name":"commit_preview","arguments":{"op_id":"p4-commit-1","preview_id":"%s"}}}
                """.formatted(previewId));

        // 4. geometry.auto_connect completes upper door half -> commit
        JsonObject autoResp = parse(handler.handle("""
                {
                  "jsonrpc":"2.0","id":14,"method":"tools/call",
                  "params":{"name":"domain_call","arguments":{"domain":"geometry","action":"auto_connect","arguments":{"op_id":"p4-auto-1","layer_id":"cabin"}}}
                }
                """));
        JsonObject autoContent = autoResp.getAsJsonObject("result").getAsJsonObject("structuredContent");
        assertEquals(1, autoContent.get("doors_completed").getAsInt());
        String autoPrv = autoContent.get("preview_id").getAsString();
        handler.handle("""
                {"jsonrpc":"2.0","id":15,"method":"tools/call","params":{"name":"commit_preview","arguments":{"op_id":"p4-commit-2","preview_id":"%s"}}}
                """.formatted(autoPrv));

        // 5. geometry.transform_layer shifts the cabin +2 on X
        JsonObject xformResp = parse(handler.handle("""
                {
                  "jsonrpc":"2.0","id":16,"method":"tools/call",
                  "params":{"name":"domain_call","arguments":{"domain":"geometry","action":"transform_layer","arguments":{"op_id":"p4-xform-1","layer_id":"cabin","translate":[2,0,0]}}}
                }
                """));
        String xformPrv = xformResp.getAsJsonObject("result").getAsJsonObject("structuredContent").get("preview_id").getAsString();
        handler.handle("""
                {"jsonrpc":"2.0","id":17,"method":"tools/call","params":{"name":"commit_preview","arguments":{"op_id":"p4-commit-3","preview_id":"%s"}}}
                """.formatted(xformPrv));

        // 6. lint.check_scene passes cleanly
        JsonObject lintResp = parse(handler.handle("""
                {
                  "jsonrpc":"2.0","id":18,"method":"tools/call",
                  "params":{"name":"domain_call","arguments":{"domain":"lint","action":"check_scene","arguments":{}}}
                }
                """));
        JsonObject lintContent = lintResp.getAsJsonObject("result").getAsJsonObject("structuredContent");
        assertTrue(lintContent.get("passed").getAsBoolean());
        assertEquals(0, lintContent.get("error_count").getAsInt());

        // 7. palette.bill summarizes materials
        JsonObject billResp = parse(handler.handle("""
                {
                  "jsonrpc":"2.0","id":19,"method":"tools/call",
                  "params":{"name":"domain_call","arguments":{"domain":"palette","action":"bill","arguments":{}}}
                }
                """));
        assertTrue(billResp.getAsJsonObject("result").getAsJsonObject("structuredContent").get("total_items").getAsInt() > 50);

        // 8. capture_preview returns standard MCP image/png content block + metadata
        JsonObject capResp = parse(handler.handle("""
                {
                  "jsonrpc":"2.0","id":20,"method":"tools/call",
                  "params":{"name":"capture_preview","arguments":{"views":["iso_ne","front"],"mode":"textured","width":320,"height":160}}
                }
                """));
        JsonObject capResult = capResp.getAsJsonObject("result");
        assertFalse(capResult.get("isError").getAsBoolean());
        assertEquals("image", capResult.getAsJsonArray("content").get(0).getAsJsonObject().get("type").getAsString());
        assertEquals("image/png", capResult.getAsJsonArray("content").get(0).getAsJsonObject().get("mimeType").getAsString());
        assertTrue(capResult.getAsJsonArray("content").get(0).getAsJsonObject().get("data").getAsString().length() > 100);
        assertFalse(capResult.getAsJsonObject("structuredContent").has("_mcp_images"));
    }

    @Test
    void fillWorldBoxSplitsLargeRegionDirectlyWithoutDiffOrRollback() {
        WorldReader fakeWorld = new WorldReader() {
            @Override public boolean isWorldLoaded() { return true; }
            @Override public String currentDimensionId() { return "minecraft:overworld"; }
            @Override public int minBuildY() { return -64; }
            @Override public int maxBuildY() { return 319; }
            @Override public String getBlockId(BlockCoord coord) { return "minecraft:oak_leaves"; }
            @Override public String getBlockStateString(BlockCoord coord) { return "minecraft:oak_leaves"; }
        };

        AtomicReference<List<BuildVolume>> capturedVolumes = new AtomicReference<>();
        AtomicInteger capturedLogicalBlocks = new AtomicInteger();
        WorldBuilder fakeBuilder = new WorldBuilder() {
            @Override public String backendId() { return "fake-queue"; }
            @Override public boolean isAvailable() { return true; }
            @Override public BuildJobStatus submitBuild(List<BlockPlacement> placements, int blocksPerTick) {
                throw new AssertionError("Direct box fill should call submitVolumes, not submitBuild");
            }
            @Override public BuildJobStatus submitVolumes(List<BuildVolume> volumes, int logicalBlockCount, int commandsPerTick) {
                capturedVolumes.set(volumes);
                capturedLogicalBlocks.set(logicalBlockCount);
                return new BuildJobStatus("job-fill-1", JobState.RUNNING, logicalBlockCount, 0, 0,
                        "Queued " + volumes.size() + " direct fill cmds");
            }
            @Override public BuildJobStatus cancelBuild() { return BuildJobStatus.idle(); }
            @Override public BuildJobStatus status() { return BuildJobStatus.idle(); }
        };

        AedixService service = new AedixService(
                AedixConfig.defaults(), fakeWorld, fakeBuilder, MainThreadDispatcher.direct(),
                Path.of("schematics"), () -> 4189
        );
        McpJsonRpcHandler handler = new McpJsonRpcHandler(new McpToolRegistry(service));

        // 1. Dry-run preview does not submit to WorldBuilder
        JsonObject dryResp = parse(handler.handle("""
                {
                  "jsonrpc":"2.0","id":30,"method":"tools/call",
                  "params":{
                    "name":"fill_world_box",
                    "arguments":{"min":[0,100,85],"max":[101,191,0],"block":"air","dry_run":true}
                  }
                }
                """));
        JsonObject dryContent = dryResp.getAsJsonObject("result").getAsJsonObject("structuredContent");
        assertTrue(dryContent.get("dry_run").getAsBoolean());
        assertEquals("minecraft:air", dryContent.get("block").getAsString());
        assertEquals(807_024, dryContent.get("total_blocks").getAsInt());
        assertEquals(36, dryContent.get("total_commands").getAsInt());
        assertEquals("top_down", dryContent.get("order").getAsString());
        assertNull(capturedVolumes.get());

        // 2. Real direct fill dispatches 36 chunked /fill volumes with zero rollback recorded
        JsonObject runResp = parse(handler.handle("""
                {
                  "jsonrpc":"2.0","id":31,"method":"tools/call",
                  "params":{
                    "name":"fill_world_box",
                    "arguments":{"min":[0,100,85],"max":[101,191,0],"block":"air"}
                  }
                }
                """));
        JsonObject runContent = runResp.getAsJsonObject("result").getAsJsonObject("structuredContent");
        assertEquals("job-fill-1", runContent.get("job_id").getAsString());
        assertEquals(36, runContent.get("total_commands").getAsInt());
        assertFalse(runContent.get("rollback_recorded").getAsBoolean());
        assertEquals(0, service.rollbacks().size());
        assertEquals(36, capturedVolumes.get().size());
        assertEquals(807_024, capturedLogicalBlocks.get());

        // 3. Respects active write-lock
        service.selection().setPos1(new BlockCoord(0, 64, 0));
        service.selection().setPos2(new BlockCoord(10, 74, 10));
        service.selection().setWriteLock(RegionBox.fromCorners(new BlockCoord(0, 64, 0), new BlockCoord(5, 70, 5)));
        JsonObject lockResp = parse(handler.handle("""
                {
                  "jsonrpc":"2.0","id":32,"method":"tools/call",
                  "params":{
                    "name":"fill_world_box",
                    "arguments":{"min":[0,64,0],"max":[8,70,8],"block":"minecraft:air"}
                  }
                }
                """));
        assertTrue(lockResp.getAsJsonObject("result").get("isError").getAsBoolean());
        assertEquals("WRITE_LOCKED", lockResp.getAsJsonObject("result").getAsJsonObject("structuredContent").get("code").getAsString());
    }

    private static JsonObject parse(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }
}
