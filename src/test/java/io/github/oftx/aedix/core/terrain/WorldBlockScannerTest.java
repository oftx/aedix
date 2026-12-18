package io.github.oftx.aedix.core.terrain;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixService;
import io.github.oftx.aedix.core.MainThreadDispatcher;
import io.github.oftx.aedix.core.config.AedixConfig;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.core.script.AedixScriptEngine;
import io.github.oftx.aedix.mcp.McpJsonRpcHandler;
import io.github.oftx.aedix.mcp.McpToolRegistry;
import io.github.oftx.aedix.world.WorldReader;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class WorldBlockScannerTest {

    private static final class MapWorldReader implements WorldReader {
        private final Map<BlockCoord, String> blocks = new HashMap<>();
        private final Map<BlockCoord, String> states = new HashMap<>();

        void put(int x, int y, int z, String id) {
            blocks.put(new BlockCoord(x, y, z), id);
        }

        void putState(int x, int y, int z, String id, String state) {
            BlockCoord c = new BlockCoord(x, y, z);
            blocks.put(c, id);
            states.put(c, state);
        }

        @Override public boolean isWorldLoaded() { return true; }
        @Override public String currentDimensionId() { return "minecraft:overworld"; }
        @Override public int minBuildY() { return -64; }
        @Override public int maxBuildY() { return 319; }

        @Override
        public String getBlockId(BlockCoord coord) {
            return blocks.getOrDefault(coord, "minecraft:air");
        }

        @Override
        public String getBlockStateString(BlockCoord coord) {
            return states.getOrDefault(coord, getBlockId(coord));
        }
    }

    @Test
    void scansHollowFloatingFrameWithExact3DCoordinatesAndFiltering() {
        MapWorldReader world = new MapWorldReader();
        // Ground sand at y=65
        for (int x = 0; x <= 6; x++) {
            world.put(x, 65, 10, "minecraft:sand");
        }
        // Floating hollow oak_log frame at z=10, x=1..5, y=67..71 (bottom bar floats above sand!)
        for (int x = 1; x <= 5; x++) {
            world.putState(x, 67, 10, "minecraft:oak_log", "minecraft:oak_log[axis=x]");
            world.putState(x, 71, 10, "minecraft:oak_log", "minecraft:oak_log[axis=x]");
        }
        for (int y = 68; y <= 70; y++) {
            world.putState(1, y, 10, "minecraft:oak_log", "minecraft:oak_log[axis=y]");
            world.putState(5, y, 10, "minecraft:oak_log", "minecraft:oak_log[axis=y]");
        }

        RegionBox box = new RegionBox(new BlockCoord(0, 65, 9), new BlockCoord(6, 72, 11));
        WorldBlockScanner.ScanResult res = WorldBlockScanner.scan(
                world, box, false, false, Set.of(), Set.of("minecraft:sand"), 1000
        );

        assertEquals("minecraft:overworld", res.dimensionId());
        assertFalse(res.truncated());
        assertEquals(16, res.totalMatchingBlocks()); // 5 bottom + 5 top + 3 left + 3 right
        assertEquals(1, res.palette().size());
        assertEquals("minecraft:oak_log", res.palette().get(0));
        assertEquals(16, res.blocks().size());

        // Verify state-preserving scan
        WorldBlockScanner.ScanResult stateRes = WorldBlockScanner.scan(
                world, box, false, true, Set.of("minecraft:oak_log"), Set.of(), 1000
        );
        assertEquals(2, stateRes.palette().size());
        assertTrue(stateRes.palette().contains("minecraft:oak_log[axis=x]"));
        assertTrue(stateRes.palette().contains("minecraft:oak_log[axis=y]"));
    }

    @Test
    void enforcesVolumeCapAndMaxBlocksTruncation() {
        MapWorldReader world = new MapWorldReader();
        for (int x = 0; x < 5; x++) {
            for (int y = 0; y < 5; y++) {
                world.put(x, y, 0, "minecraft:stone");
            }
        }
        WorldBlockScanner.ScanResult truncated = WorldBlockScanner.scan(
                world, new RegionBox(new BlockCoord(0, 0, 0), new BlockCoord(4, 4, 0)),
                false, false, Set.of(), Set.of(), 10
        );
        assertTrue(truncated.truncated());
        assertEquals(10, truncated.blocks().size());
        assertEquals(25, truncated.totalMatchingBlocks());

        RegionBox tooBig = new RegionBox(new BlockCoord(0, 0, 0), new BlockCoord(50, 50, 50));
        AedixException ex = assertThrows(AedixException.class, () ->
                WorldBlockScanner.scan(world, tooBig, false, false, Set.of(), Set.of(), 100));
        assertEquals(AedixException.ErrorCode.OUT_OF_BOUNDS, ex.code());
    }

    @Test
    void scanWorldBlocksWorksViaMcpAndScriptWorldBlockBuiltin() {
        MapWorldReader world = new MapWorldReader();
        world.put(10, 70, 20, "minecraft:oak_log");
        world.put(11, 70, 20, "minecraft:oak_log");
        world.put(10, 71, 20, "minecraft:oak_log");

        AedixService service = new AedixService(AedixConfig.defaults(), world, MainThreadDispatcher.direct());
        service.setSceneOrigin(new BlockCoord(10, 70, 20));
        McpJsonRpcHandler handler = new McpJsonRpcHandler(new McpToolRegistry(service));

        JsonObject resp = JsonParser.parseString(handler.handle("""
                {
                  "jsonrpc":"2.0",
                  "id":1,
                  "method":"tools/call",
                  "params":{
                    "name":"domain_call",
                    "arguments":{
                      "domain":"world",
                      "action":"scan_world_blocks",
                      "arguments":{
                        "min":[10,70,20],
                        "max":[12,72,20]
                      }
                    }
                  }
                }
                """)).getAsJsonObject();
        JsonObject sc = resp.getAsJsonObject("result").getAsJsonObject("structuredContent");
        assertEquals(3, sc.get("returned_blocks").getAsInt());
        JsonArray palette = sc.getAsJsonArray("palette");
        assertEquals("minecraft:oak_log", palette.get(0).getAsString());

        // Test worldBlock(lx, ly, lz) in AedixScriptEngine
        AedixScriptEngine.ScriptResult scriptRes = AedixScriptEngine.execute(
                """
                for x in range(0, 3) {
                    if (worldBlock(x, 0, 0) == "minecraft:air") {
                        set(x, 0, 0, "minecraft:white_concrete");
                    }
                }
                """,
                null,
                new BlockCoord(10, 70, 20),
                null,
                null,
                (wx, wy, wz) -> world.getBlockId(new BlockCoord(wx, wy, wz)),
                AedixScriptEngine.ScriptLimits.defaults()
        );
        // Only (2, 0, 0) (world 12, 70, 20) was air; (0,0,0) and (1,0,0) were oak_log
        assertEquals(1, scriptRes.blocks().size());
        assertEquals("minecraft:white_concrete", scriptRes.blocks().get(new BlockCoord(2, 0, 0)));
    }
}
