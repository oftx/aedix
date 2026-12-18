package io.github.oftx.aedix.core;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.oftx.aedix.core.config.AedixConfig;
import io.github.oftx.aedix.core.hologram.HologramSettings;
import io.github.oftx.aedix.core.hologram.HologramSnapshot;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.mcp.McpJsonRpcHandler;
import io.github.oftx.aedix.mcp.McpToolRegistry;
import io.github.oftx.aedix.world.WorldBuilder;
import io.github.oftx.aedix.world.WorldReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UnconstrainedFreeformModeTest {

    @Test
    void supportsFullWorkflowWithoutSelectionIncludingNegativeCoordsAndOriginMove(@TempDir Path tempDir) {
        Map<BlockCoord, String> worldBlocks = new HashMap<>();
        WorldReader fakeWorld = new WorldReader() {
            @Override public boolean isWorldLoaded() { return true; }
            @Override public String currentDimensionId() { return "minecraft:overworld"; }
            @Override public int minBuildY() { return -64; }
            @Override public int maxBuildY() { return 319; }
            @Override public Optional<BlockCoord> playerPosition() { return Optional.of(new BlockCoord(100, 65, 200)); }
            @Override public String playerFacing() { return "north"; }
            @Override public Optional<BlockCoord> targetBlock(double maxDistance) { return Optional.of(new BlockCoord(110, 64, 190)); }
            @Override public String getBlockId(BlockCoord coord) {
                String placed = worldBlocks.get(coord);
                if (placed != null) {
                    int idx = placed.indexOf('[');
                    return idx >= 0 ? placed.substring(0, idx) : placed;
                }
                if (coord.x() == 135 && coord.z() == 190 && coord.y() <= 66) {
                    return "minecraft:stone";
                }
                return coord.y() <= 64 ? "minecraft:grass_block" : "minecraft:air";
            }
            @Override public String getBlockStateString(BlockCoord coord) {
                return worldBlocks.getOrDefault(coord, getBlockId(coord));
            }
        };

        WorldBuilder fakeBuilder = new WorldBuilder() {
            private BuildJobStatus status = BuildJobStatus.idle();
            @Override public boolean isAvailable() { return true; }
            @Override public String backendId() { return "test-builder"; }
            @Override public BuildJobStatus submitBuild(List<BlockPlacement> placements, int blocksPerTick) {
                for (BlockPlacement p : placements) {
                    worldBlocks.put(p.worldPos(), p.blockState());
                }
                status = new BuildJobStatus("job-1", JobState.COMPLETED, placements.size(), placements.size(), 0, "done");
                return status;
            }
            @Override public BuildJobStatus cancelBuild() { return status; }
            @Override public BuildJobStatus status() { return status; }
        };

        AedixService service = new AedixService(
                AedixConfig.defaults(),
                fakeWorld,
                fakeBuilder,
                MainThreadDispatcher.direct(),
                tempDir,
                () -> 4778
        );
        McpJsonRpcHandler handler = new McpJsonRpcHandler(new McpToolRegistry(service));

        // 1. Session status starts unconstrained with live player context
        JsonObject status = callTool(handler, "get_session_status", "{}");
        assertTrue(status.get("unconstrained_mode").getAsBoolean());
        assertTrue(!status.has("selection") || status.get("selection").isJsonNull());
        assertEquals("north", status.getAsJsonObject("player").get("facing").getAsString());
        assertEquals(110, status.getAsJsonObject("player").getAsJsonArray("target_block").get(0).getAsInt());

        // 2. Preview + commit negative & wide coordinates with zero selection (auto-anchors to target_block 110,64,190)
        JsonObject prev = callDomain(handler, "scene", "preview_voxel_ops", """
                {
                  "op_id": "free-1",
                  "layer_id": "plaza",
                  "auto_connect": false,
                  "ops": [
                    {"type": "fill_box", "from": [-5, 0, -4], "to": [5, 0, 4], "block": "minecraft:stone_bricks"},
                    {"type": "set_block", "pos": [0, 1, 4], "block": "minecraft:oak_door[facing=south,half=lower]"}
                  ]
                }
                """);
        String prevId = prev.get("preview_id").getAsString();
        JsonObject committed = callDomain(handler, "scene", "commit_preview", """
                {"op_id": "free-2", "preview_id": "%s"}
                """.formatted(prevId));
        assertTrue(committed.get("committed").getAsBoolean());
        assertEquals(new BlockCoord(110, 64, 190), service.effectiveOrigin());

        // 3. Script engine queries distant dynamic terrain (x=+25 -> world x=135 where ground is y=66 -> local y=2)
        JsonObject scriptRes = callTool(handler, "domain_call", """
                {
                  "domain": "script",
                  "action": "run_script",
                  "arguments": {
                    "op_id": "free-script-1",
                    "layer_id": "tower",
                    "script": "let gy = groundY(25, 0); log('gy=' + gy); set(25, gy + 1, 0, 'minecraft:deepslate_bricks');"
                  }
                }
                """);
        assertEquals("gy=2", scriptRes.getAsJsonArray("logs").get(0).getAsString());
        callDomain(handler, "scene", "commit_preview", """
                {"op_id": "free-script-commit", "preview_id": "%s"}
                """.formatted(scriptRes.get("preview_id").getAsString()));

        // 4. Auto-connect + lint + capture_preview all work without selection
        JsonObject autoRes = callTool(handler, "domain_call", """
                {"domain": "geometry", "action": "auto_connect", "arguments": {"op_id": "free-auto", "layer_id": "plaza"}}
                """);
        assertEquals(1, autoRes.get("doors_completed").getAsInt());
        callDomain(handler, "scene", "commit_preview", """
                {"op_id": "free-auto-commit", "preview_id": "%s"}
                """.formatted(autoRes.get("preview_id").getAsString()));

        JsonObject lintRes = callTool(handler, "domain_call", """
                {"domain": "lint", "action": "check_scene", "arguments": {}}
                """);
        assertTrue(lintRes.get("passed").getAsBoolean());
        assertTrue(lintRes.get("terrain_aware").getAsBoolean());

        JsonObject capRes = callTool(handler, "capture_preview", """
                {"view": "iso_ne", "mode": "textured", "width": 240, "height": 180}
                """);
        assertTrue(capRes.get("rendered_voxels").getAsInt() >= 100);
        assertTrue(capRes.get("terrain_voxels").getAsInt() > 0);

        // 5. Move scene origin and verify HologramSnapshot world coords shift immediately
        JsonObject moved = callDomain(handler, "world", "set_scene_origin", """
                {"origin": [120, 64, 210]}
                """);
        assertEquals(120, moved.getAsJsonArray("scene_origin").get(0).getAsInt());
        HologramSnapshot holo = HologramSnapshot.build(
                service.selection().snapshot(),
                service.effectiveOrigin(),
                service.originVersion(),
                service.scene(),
                new HologramSettings()
        );
        assertTrue(holo.voxels().containsKey(new BlockCoord(115, 64, 206)));

        // 6. Export .litematic + apply_to_world + rollback_world_build all succeed without selection
        JsonObject exported = callDomain(handler, "io", "export_litematic", """
                {"name": "freeform_plaza"}
                """);
        assertTrue(exported.get("exported").getAsBoolean());
        assertTrue(Files.exists(Path.of(exported.get("path").getAsString())));

        JsonObject built = callTool(handler, "apply_to_world", "{}");
        assertTrue(built.get("queued_blocks").getAsInt() > 0);
        assertEquals("minecraft:stone_bricks", worldBlocks.get(new BlockCoord(115, 64, 206)));

        JsonObject rolledBack = callTool(handler, "rollback_world_build", "{}");
        assertTrue(rolledBack.get("restored_blocks").getAsInt() > 0);
        assertEquals("minecraft:grass_block", worldBlocks.get(new BlockCoord(115, 64, 206)));
    }

    private static JsonObject callDomain(McpJsonRpcHandler handler, String domain, String action, String argsJson) {
        String wrapped = """
                {"domain":"%s","action":"%s","arguments":%s}
                """.formatted(domain, action, argsJson);
        return callTool(handler, "domain_call", wrapped);
    }

    private static JsonObject callTool(McpJsonRpcHandler handler, String name, String argsJson) {
        String req = """
                {"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"%s","arguments":%s}}
                """.formatted(name, argsJson);
        JsonObject resp = JsonParser.parseString(handler.handle(req)).getAsJsonObject();
        JsonObject result = resp.getAsJsonObject("result");
        assertFalse(result.get("isError").getAsBoolean(), "Tool " + name + " failed: " + result);
        return result.getAsJsonObject("structuredContent");
    }
}
