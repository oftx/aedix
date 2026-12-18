package io.github.oftx.aedix.core.export;

import com.google.gson.JsonParser;
import io.github.oftx.aedix.core.AedixService;
import io.github.oftx.aedix.core.MainThreadDispatcher;
import io.github.oftx.aedix.core.config.AedixConfig;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.mcp.McpJsonRpcHandler;
import io.github.oftx.aedix.mcp.McpToolRegistry;
import io.github.oftx.aedix.world.WorldReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LitematicAndWorldImportTest {

    @Test
    void litematicExportImportRoundTripPreservesBlockStatesAndOffset(@TempDir Path tempDir) throws Exception {
        Map<BlockCoord, String> original = new LinkedHashMap<>();
        original.put(new BlockCoord(2, 1, 3), "minecraft:stone_bricks");
        original.put(new BlockCoord(3, 1, 3), "minecraft:oak_stairs[facing=north,half=bottom,shape=straight]");
        original.put(new BlockCoord(4, 2, 5), "minecraft:oak_log[axis=x]");

        RegionBox box = new RegionBox(new BlockCoord(0, 0, 0), new BlockCoord(10, 10, 10));
        LitematicWriter.ExportResult exported = LitematicWriter.writeToFile(
                tempDir, "tower_part", "AedixTest", "Round-trip test", box, original, true, 4325
        );
        assertTrue(Files.isRegularFile(exported.filePath()));

        LitematicReader.ImportData imported = LitematicReader.readFromSchematicsDir(
                tempDir, "tower_part", new BlockCoord(10, 0, -5)
        );
        assertEquals("tower_part", imported.name());
        assertEquals("AedixTest", imported.author());
        assertEquals(3, imported.totalBlocks());
        assertEquals(3, imported.sizeX());
        assertEquals(2, imported.sizeY());
        assertEquals(3, imported.sizeZ());

        // Tight bounds normalized min (2,1,3) -> (0,0,0), then shifted by offset (10,0,-5)
        assertEquals("minecraft:stone_bricks", imported.blocks().get(new BlockCoord(10, 0, -5)));
        assertEquals("minecraft:oak_stairs[facing=north,half=bottom,shape=straight]",
                imported.blocks().get(new BlockCoord(11, 0, -5)));
        assertEquals("minecraft:oak_log[axis=x]", imported.blocks().get(new BlockCoord(12, 1, -3)));
    }

    @Test
    void litematicReaderHandlesNegativeRegionSizes(@TempDir Path tempDir) throws Exception {
        // Build a synthetic .litematic with negative Size.x = -3, Position.x = 5 -> world X in [3..5]
        Map<BlockCoord, String> local = Map.of(
                new BlockCoord(0, 0, 0), "minecraft:bricks",
                new BlockCoord(2, 1, 0), "minecraft:gold_block"
        );
        Map<String, Integer> paletteIdx = Map.of(
                "minecraft:air", 0,
                "minecraft:bricks", 1,
                "minecraft:gold_block", 2
        );
        long[] packed = LitematicWriter.packBlockStates(3, 2, 1, 0, 0, 0, local, paletteIdx, 2);

        byte[] gz = NbtWriter.writeGzippedRootCompound(w -> {
            w.writeInt("Version", 6);
            w.beginCompound("Metadata");
            w.writeString("Name", "neg_size");
            w.endCompound();
            w.beginCompound("Regions");
            w.beginCompound("Main");
            w.beginCompound("Position");
            w.writeInt("x", 5);
            w.writeInt("y", 10);
            w.writeInt("z", 0);
            w.endCompound();
            w.beginCompound("Size");
            w.writeInt("x", -3);
            w.writeInt("y", 2);
            w.writeInt("z", 1);
            w.endCompound();
            w.beginList("BlockStatePalette", NbtWriter.TAG_COMPOUND, 3);
            w.writeString("Name", "minecraft:air");
            w.endCompound();
            w.writeString("Name", "minecraft:bricks");
            w.endCompound();
            w.writeString("Name", "minecraft:gold_block");
            w.endCompound();
            w.writeLongArray("BlockStates", packed);
            w.endCompound();
            w.endCompound();
        });
        Path file = tempDir.resolve("neg_size.litematic");
        Files.write(file, gz);

        LitematicReader.ImportData data = LitematicReader.readFromFile(file, null);
        assertEquals(2, data.totalBlocks());
        assertEquals("minecraft:bricks", data.blocks().get(new BlockCoord(0, 0, 0)));
        assertEquals("minecraft:gold_block", data.blocks().get(new BlockCoord(2, 1, 0)));
    }

    @Test
    void importWorldRegionAndAtomicTransformSceneWorkViaMcp(@TempDir Path tempDir) {
        Map<BlockCoord, String> worldBlocks = new HashMap<>();
        worldBlocks.put(new BlockCoord(100, 64, 200), "minecraft:stone_bricks");
        worldBlocks.put(new BlockCoord(101, 64, 200), "minecraft:oak_stairs[facing=north,half=bottom,shape=straight]");
        worldBlocks.put(new BlockCoord(100, 65, 200), "minecraft:oak_log[axis=z]");
        worldBlocks.put(new BlockCoord(102, 64, 200), "minecraft:dirt"); // excluded below

        WorldReader fakeWorld = new WorldReader() {
            @Override public boolean isWorldLoaded() { return true; }
            @Override public String currentDimensionId() { return "minecraft:overworld"; }
            @Override public int minBuildY() { return -64; }
            @Override public int maxBuildY() { return 320; }
            @Override public String getBlockId(BlockCoord worldPos) {
                String s = worldBlocks.getOrDefault(worldPos, "minecraft:air");
                int idx = s.indexOf('[');
                return idx >= 0 ? s.substring(0, idx) : s;
            }
            @Override public String getBlockStateString(BlockCoord worldPos) {
                return worldBlocks.getOrDefault(worldPos, "minecraft:air");
            }
        };

        AedixService service = new AedixService(
                AedixConfig.defaults(), fakeWorld, null, MainThreadDispatcher.direct(), tempDir, () -> 4325
        );
        McpJsonRpcHandler handler = new McpJsonRpcHandler(new McpToolRegistry(service));

        // 1. Import world region with auto_commit=true and exclude minecraft:dirt
        String importReq = """
                {
                  "jsonrpc":"2.0","id":1,"method":"tools/call",
                  "params":{
                    "name":"domain_call",
                    "arguments":{
                      "domain":"io",
                      "action":"import_world_region",
                      "arguments":{
                        "min":[100,64,200],"max":[102,66,202],
                        "layer_id":"house_base",
                        "exclude_blocks":["minecraft:dirt"],
                        "rebase_origin":true,
                        "auto_commit":true,
                        "op_id":"imp-world-1"
                      }
                    }
                  }
                }
                """;
        var importResp = JsonParser.parseString(handler.handle(importReq)).getAsJsonObject()
                .getAsJsonObject("result").getAsJsonObject("structuredContent");
        assertTrue(importResp.get("imported").getAsBoolean());
        assertTrue(importResp.get("committed").getAsBoolean());
        assertEquals(3, importResp.get("imported_blocks").getAsInt());
        assertEquals(new BlockCoord(100, 64, 200), service.effectiveOrigin());
        assertEquals("minecraft:oak_stairs[facing=north,half=bottom,shape=straight]",
                service.scene().layerBlocks("house_base").get(new BlockCoord(1, 0, 0)));

        // 2. Rotate whole scene 90 degrees CW via geometry.transform_scene
        String rotReq = """
                {
                  "jsonrpc":"2.0","id":2,"method":"tools/call",
                  "params":{
                    "name":"domain_call",
                    "arguments":{
                      "domain":"geometry",
                      "action":"transform_scene",
                      "arguments":{"op_id":"rot-all-1","rotate_y":90}
                    }
                  }
                }
                """;
        var rotResp = JsonParser.parseString(handler.handle(rotReq)).getAsJsonObject()
                .getAsJsonObject("result").getAsJsonObject("structuredContent");
        assertTrue(rotResp.get("transformed").getAsBoolean());
        assertEquals(90, rotResp.get("rotate_y").getAsInt());

        // Verify directional states rotated (north -> east, axis=z -> axis=x)
        Map<BlockCoord, String> rotated = service.scene().layerBlocks("house_base");
        assertTrue(rotated.values().stream().anyMatch(s -> s.contains("facing=east")));
        assertTrue(rotated.values().stream().anyMatch(s -> s.equals("minecraft:oak_log[axis=x]")));

        // 3. Single undo restores original orientation
        service.scene().undo("undo-rot-1", null);
        assertEquals("minecraft:oak_stairs[facing=north,half=bottom,shape=straight]",
                service.scene().layerBlocks("house_base").get(new BlockCoord(1, 0, 0)));
    }
}
