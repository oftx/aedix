package io.github.oftx.aedix.core.geometry;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.oftx.aedix.core.AedixService;
import io.github.oftx.aedix.core.MainThreadDispatcher;
import io.github.oftx.aedix.core.config.AedixConfig;
import io.github.oftx.aedix.core.lint.ArchitecturalLinter;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.mcp.McpToolRegistry;
import io.github.oftx.aedix.world.WorldBuilder;
import io.github.oftx.aedix.world.WorldReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AutoConnectorAndWorldContextTest {

    private static final class FakeWorld implements WorldReader, WorldBuilder {
        final Map<BlockCoord, String> blocks = new HashMap<>();
        final List<BlockPlacement> lastSubmitted = new ArrayList<>();
        BuildJobStatus lastStatus = BuildJobStatus.idle();

        @Override
        public boolean isWorldLoaded() {
            return true;
        }

        @Override
        public String currentDimensionId() {
            return "minecraft:overworld";
        }

        @Override
        public int minBuildY() {
            return -64;
        }

        @Override
        public int maxBuildY() {
            return 319;
        }

        @Override
        public String getBlockId(BlockCoord coord) {
            String full = getBlockStateString(coord);
            int idx = full.indexOf('[');
            return idx >= 0 ? full.substring(0, idx) : full;
        }

        @Override
        public String getBlockStateString(BlockCoord coord) {
            return blocks.getOrDefault(coord, "minecraft:air");
        }

        @Override
        public String backendId() {
            return "fake-world";
        }

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public BuildJobStatus submitBuild(List<BlockPlacement> placements, int blocksPerTick) {
            lastSubmitted.clear();
            lastSubmitted.addAll(placements);
            for (BlockPlacement p : placements) {
                blocks.put(p.worldPos(), p.blockState());
            }
            lastStatus = new BuildJobStatus("job-test", JobState.COMPLETED, placements.size(), placements.size(), 0, "done");
            return lastStatus;
        }

        @Override
        public BuildJobStatus cancelBuild() {
            lastStatus = new BuildJobStatus("job-test", JobState.CANCELLED, 0, 0, 0, "cancelled");
            return lastStatus;
        }

        @Override
        public BuildJobStatus status() {
            return lastStatus;
        }
    }

    @Test
    void mirrorFlipsDoubleChestTypeWithoutAffectingSlabs() {
        assertEquals("minecraft:chest[facing=south,type=right]",
                BlockStateUtil.mirror("minecraft:chest[facing=south,type=left]", "x"));
        assertEquals("minecraft:chest[facing=west,type=right]",
                BlockStateUtil.mirror("minecraft:chest[facing=east,type=left]", "x"));
        assertEquals("minecraft:trapped_chest[facing=south,type=left]",
                BlockStateUtil.mirror("minecraft:trapped_chest[facing=north,type=right]", "z"));
        assertEquals("minecraft:chest[facing=south,type=single]",
                BlockStateUtil.mirror("minecraft:chest[facing=south,type=single]", "x"));
        // Slabs also use 'type', must not be touched
        assertEquals("minecraft:oak_slab[type=top]",
                BlockStateUtil.mirror("minecraft:oak_slab[type=top]", "x"));
        assertEquals("minecraft:oak_slab[type=bottom]",
                BlockStateUtil.mirror("minecraft:oak_slab[type=bottom]", "z"));

        // Mirroring a valid south-facing double chest across X produces a valid double chest
        // For facing=south: right is at west (x=2), left is at east (x=3)
        Map<BlockCoord, String> src = new LinkedHashMap<>();
        src.put(new BlockCoord(2, 1, 2), "minecraft:chest[facing=south,type=right]");
        src.put(new BlockCoord(3, 1, 2), "minecraft:chest[facing=south,type=left]");

        var mirrored = LayerTransformer.transform(src, 0, "x", new BlockCoord(0, 0, 0), new BlockCoord(2, 1, 2));
        // x=2 stays at 2 (becomes type=left -> east half), x=3 moves to 1 (becomes type=right -> west half)
        assertEquals("minecraft:chest[facing=south,type=right]", mirrored.blocks().get(new BlockCoord(1, 1, 2)));
        assertEquals("minecraft:chest[facing=south,type=left]", mirrored.blocks().get(new BlockCoord(2, 1, 2)));

        var lint = ArchitecturalLinter.lint(mirrored.blocks(), null, new BlockCoord(0, 0, 0), null,
                Set.of("multiblock_pairing"), 20, null);
        assertEquals(0, lint.issues().size(), "Mirrored double chest should have zero multiblock_pairing issues");
    }

    @Test
    void autoConnectorRepairsSwappedOutwardDoubleChestAndPairsAdjacentChests() {
        // Exact inside-out double chest bug: facing=south with left at x=2 (connects west!) and right at x=3 (connects east!)
        Map<BlockCoord, String> layer = new LinkedHashMap<>();
        layer.put(new BlockCoord(2, 1, 2), "minecraft:chest[facing=south,type=left]");
        layer.put(new BlockCoord(3, 1, 2), "minecraft:chest[facing=south,type=right]");
        // Adjacent facing=north chests with omitted type -> should auto-pair (left at x=2, right at x=3)
        layer.put(new BlockCoord(2, 1, 5), "minecraft:chest[facing=north]");
        layer.put(new BlockCoord(3, 1, 5), "minecraft:chest[facing=north]");
        // Adjacent facing=north chests with explicit type=single -> preserved when preserveExplicitStates=true
        layer.put(new BlockCoord(2, 1, 8), "minecraft:chest[facing=north,type=single]");
        layer.put(new BlockCoord(3, 1, 8), "minecraft:chest[facing=north,type=single]");

        var preservedRes = AutoConnector.connect(layer, layer, null, true);
        assertEquals("minecraft:chest[facing=south,type=right]", preservedRes.updatedLayerBlocks().get(new BlockCoord(2, 1, 2)));
        assertEquals("minecraft:chest[facing=south,type=left]", preservedRes.updatedLayerBlocks().get(new BlockCoord(3, 1, 2)));
        assertEquals("minecraft:chest[facing=north,type=left]", preservedRes.updatedLayerBlocks().get(new BlockCoord(2, 1, 5)));
        assertEquals("minecraft:chest[facing=north,type=right]", preservedRes.updatedLayerBlocks().get(new BlockCoord(3, 1, 5)));
        assertEquals("minecraft:chest[facing=north,type=single]", preservedRes.updatedLayerBlocks().get(new BlockCoord(2, 1, 8)));
        assertEquals("minecraft:chest[facing=north,type=single]", preservedRes.updatedLayerBlocks().get(new BlockCoord(3, 1, 8)));
        assertEquals(4, preservedRes.chestsUpdated());

        // With preserveExplicitStates=false, explicit single chests also pair
        var fullRes = AutoConnector.connect(layer, layer, null, false);
        assertEquals("minecraft:chest[facing=north,type=left]", fullRes.updatedLayerBlocks().get(new BlockCoord(2, 1, 8)));
        assertEquals("minecraft:chest[facing=north,type=right]", fullRes.updatedLayerBlocks().get(new BlockCoord(3, 1, 8)));
        assertEquals(6, fullRes.chestsUpdated());
    }

    @Test
    void preserveExplicitStatesKeepsAuthoredPropertiesWhileComputingOmittedOnes() {
        Map<BlockCoord, String> layer = new LinkedHashMap<>();
        // Corner stair setup: facing=north at (2,1,2) with front neighbor facing=west at (2,1,1) -> outer_left
        layer.put(new BlockCoord(2, 1, 2), "minecraft:oak_stairs[facing=north,half=bottom,shape=straight]");
        layer.put(new BlockCoord(2, 1, 1), "minecraft:oak_stairs[facing=west,half=bottom]");
        // Another corner stair WITHOUT explicit shape -> should compute outer_left
        layer.put(new BlockCoord(5, 1, 2), "minecraft:oak_stairs[facing=north,half=bottom]");
        layer.put(new BlockCoord(5, 1, 1), "minecraft:oak_stairs[facing=west,half=bottom]");
        // Fence with explicit east=false next to stone_bricks on east and north
        layer.put(new BlockCoord(8, 1, 5), "minecraft:oak_fence[east=false]");
        layer.put(new BlockCoord(9, 1, 5), "minecraft:stone_bricks");
        layer.put(new BlockCoord(8, 1, 4), "minecraft:stone_bricks");

        var res = AutoConnector.connect(layer, layer, null, true);
        // Explicit shape=straight is preserved
        assertEquals("minecraft:oak_stairs[facing=north,half=bottom,shape=straight]",
                res.updatedLayerBlocks().get(new BlockCoord(2, 1, 2)));
        // Omitted shape is computed
        assertEquals("minecraft:oak_stairs[facing=north,half=bottom,shape=outer_left]",
                res.updatedLayerBlocks().get(new BlockCoord(5, 1, 2)));
        // Fence keeps explicit east=false while computing omitted north=true
        String fenceState = res.updatedLayerBlocks().get(new BlockCoord(8, 1, 5));
        assertTrue(fenceState.contains("east=false"), "Explicit east=false should be preserved: " + fenceState);
        assertTrue(fenceState.contains("north=true"), "Omitted north should connect: " + fenceState);
    }

    @Test
    void geometryAutoConnectWithWorldNeighborsAndSceneAirOverride(@TempDir Path tempDir) {
        FakeWorld world = new FakeWorld();
        // Existing world blocks around origin (10, 64, 20)
        world.blocks.put(new BlockCoord(11, 64, 20), "minecraft:stone_bricks"); // east of local (0,0,0)
        world.blocks.put(new BlockCoord(9, 64, 20), "minecraft:stone_bricks");  // west of local (0,0,0), overridden by scene air

        AedixService service = new AedixService(
                AedixConfig.defaults(), world, world, MainThreadDispatcher.direct(), tempDir, () -> 4325
        );
        service.setSceneOrigin(new BlockCoord(10, 64, 20));
        McpToolRegistry registry = new McpToolRegistry(service);

        // Stage and commit a renovation layer containing a fence at (0,0,0) and explicit air at (-1,0,0)
        JsonObject previewArgs = new JsonObject();
        previewArgs.addProperty("op_id", "p1");
        previewArgs.addProperty("layer_id", "reno");
        JsonArray ops = new JsonArray();
        ops.add(setBlockOp(0, 0, 0, "minecraft:oak_fence"));
        ops.add(setBlockOp(-1, 0, 0, "minecraft:air"));
        previewArgs.add("ops", ops);
        Map<String, Object> pRes = callDomain(registry, "scene", "preview_voxel_ops", previewArgs);

        JsonObject commitArgs = new JsonObject();
        commitArgs.addProperty("op_id", "c1");
        commitArgs.addProperty("preview_id", (String) pRes.get("preview_id"));
        callDomain(registry, "scene", "commit_preview", commitArgs);

        // 1) geometry.auto_connect with include_world_neighbors=false -> no east connection
        JsonObject acNoWorld = new JsonObject();
        acNoWorld.addProperty("domain", "geometry");
        acNoWorld.addProperty("action", "auto_connect");
        JsonObject acNoWorldArgs = new JsonObject();
        acNoWorldArgs.addProperty("op_id", "ac-no-world");
        acNoWorldArgs.addProperty("layer_id", "reno");
        acNoWorldArgs.addProperty("include_world_neighbors", false);
        acNoWorld.add("arguments", acNoWorldArgs);
        Map<String, Object> acRes1 = registry.callTool("domain_call", acNoWorld);
        assertEquals(0, acRes1.get("world_neighbors_sampled"));

        // 2) geometry.auto_connect with include_world_neighbors=true -> connects east=true, respects air west=false
        JsonObject acWithWorld = new JsonObject();
        acWithWorld.addProperty("domain", "geometry");
        acWithWorld.addProperty("action", "auto_connect");
        JsonObject acWithWorldArgs = new JsonObject();
        acWithWorldArgs.addProperty("op_id", "ac-with-world");
        acWithWorldArgs.addProperty("layer_id", "reno");
        acWithWorldArgs.addProperty("include_world_neighbors", true);
        acWithWorld.add("arguments", acWithWorldArgs);
        Map<String, Object> acRes2 = registry.callTool("domain_call", acWithWorld);
        assertEquals(true, acRes2.get("include_world_neighbors"));
        assertTrue(((Number) acRes2.get("world_neighbors_sampled")).intValue() >= 1);

        JsonObject commitAc = new JsonObject();
        commitAc.addProperty("op_id", "c2");
        commitAc.addProperty("preview_id", (String) acRes2.get("preview_id"));
        callDomain(registry, "scene", "commit_preview", commitAc);

        String fence = service.scene().mergedBlocks().get(new BlockCoord(0, 0, 0));
        assertTrue(fence.contains("east=true"), "Fence should connect to live world stone_bricks: " + fence);
        assertTrue(fence.contains("west=false"), "Scene air at (-1,0,0) must override live world stone_bricks: " + fence);
    }

    @Test
    void previewVoxelOpsAndRunScriptSupportAutoConnectAndWorldNeighbors(@TempDir Path tempDir) {
        FakeWorld world = new FakeWorld();
        // Existing world stair at (10, 64, 19) facing west -> local (0, 0, -1)
        world.blocks.put(new BlockCoord(10, 64, 19), "minecraft:spruce_stairs[facing=west,half=bottom,shape=straight]");

        AedixService service = new AedixService(
                AedixConfig.defaults(), world, world, MainThreadDispatcher.direct(), tempDir, () -> 4325
        );
        service.setSceneOrigin(new BlockCoord(10, 64, 20));
        McpToolRegistry registry = new McpToolRegistry(service);

        // 1) preview_voxel_ops with auto_connect=true and include_world_neighbors=true
        JsonObject previewArgs = new JsonObject();
        previewArgs.addProperty("op_id", "p-ac");
        previewArgs.addProperty("layer_id", "trim");
        previewArgs.addProperty("auto_connect", true);
        previewArgs.addProperty("include_world_neighbors", true);
        JsonArray ops = new JsonArray();
        ops.add(setBlockOp(0, 0, 0, "minecraft:spruce_stairs[facing=north,half=bottom]"));
        previewArgs.add("ops", ops);
        Map<String, Object> pRes = callDomain(registry, "scene", "preview_voxel_ops", previewArgs);
        assertEquals(true, pRes.get("auto_connected"));
        assertEquals(1, pRes.get("auto_connect_states_fixed"));
        assertEquals(1, pRes.get("world_neighbors_sampled"));

        JsonObject commitArgs = new JsonObject();
        commitArgs.addProperty("op_id", "c-ac");
        commitArgs.addProperty("preview_id", (String) pRes.get("preview_id"));
        callDomain(registry, "scene", "commit_preview", commitArgs);

        assertEquals("minecraft:spruce_stairs[facing=north,half=bottom,shape=outer_left]",
                service.scene().mergedBlocks().get(new BlockCoord(0, 0, 0)));

        // 2) script.run_script with auto_connect=true repairs swapped double chest in one call
        JsonObject scriptCall = new JsonObject();
        scriptCall.addProperty("domain", "script");
        scriptCall.addProperty("action", "run_script");
        JsonObject scriptArgs = new JsonObject();
        scriptArgs.addProperty("op_id", "s-ac");
        scriptArgs.addProperty("layer_id", "chests");
        scriptArgs.addProperty("auto_connect", true);
        scriptArgs.addProperty("script",
                "set(2, 0, 0, \"minecraft:chest[facing=south,type=left]\");\n"
                        + "set(3, 0, 0, \"minecraft:chest[facing=south,type=right]\");\n");
        scriptCall.add("arguments", scriptArgs);

        Map<String, Object> sRes = registry.callTool("domain_call", scriptCall);
        assertEquals(true, sRes.get("auto_connected"));
        assertEquals(2, sRes.get("chests_updated"));

        JsonObject commitScript = new JsonObject();
        commitScript.addProperty("op_id", "c-s-ac");
        commitScript.addProperty("preview_id", (String) sRes.get("preview_id"));
        callDomain(registry, "scene", "commit_preview", commitScript);

        assertEquals("minecraft:chest[facing=south,type=right]",
                service.scene().mergedBlocks().get(new BlockCoord(2, 0, 0)));
        assertEquals("minecraft:chest[facing=south,type=left]",
                service.scene().mergedBlocks().get(new BlockCoord(3, 0, 0)));
    }

    @Test
    void applyToWorldAutoConnectConvenienceFallback(@TempDir Path tempDir) {
        FakeWorld world = new FakeWorld();
        // Existing world stair at (10, 64, 19) facing west
        world.blocks.put(new BlockCoord(10, 64, 19), "minecraft:spruce_stairs[facing=west,half=bottom,shape=straight]");

        AedixService service = new AedixService(
                AedixConfig.defaults(), world, world, MainThreadDispatcher.direct(), tempDir, () -> 4325
        );
        service.setSceneOrigin(new BlockCoord(10, 64, 20));
        McpToolRegistry registry = new McpToolRegistry(service);

        // Stage & commit WITHOUT auto_connect
        JsonObject previewArgs = new JsonObject();
        previewArgs.addProperty("op_id", "p-raw");
        previewArgs.addProperty("layer_id", "roof");
        previewArgs.addProperty("auto_connect", false);
        JsonArray ops = new JsonArray();
        ops.add(setBlockOp(0, 0, 0, "minecraft:spruce_stairs[facing=north,half=bottom]"));
        previewArgs.add("ops", ops);
        Map<String, Object> pRes = callDomain(registry, "scene", "preview_voxel_ops", previewArgs);

        JsonObject commitArgs = new JsonObject();
        commitArgs.addProperty("op_id", "c-raw");
        commitArgs.addProperty("preview_id", (String) pRes.get("preview_id"));
        callDomain(registry, "scene", "commit_preview", commitArgs);

        // Apply to world WITH auto_connect=true and include_world_neighbors=true
        JsonObject applyArgs = new JsonObject();
        applyArgs.addProperty("auto_connect", true);
        applyArgs.addProperty("include_world_neighbors", true);
        Map<String, Object> applyRes = registry.callTool("apply_to_world", applyArgs);

        assertEquals(true, applyRes.get("auto_connected"));
        assertEquals(1, applyRes.get("auto_connect_states_fixed"));
        assertTrue(((Number) applyRes.get("world_neighbors_sampled")).intValue() >= 1);
        assertEquals("minecraft:spruce_stairs[facing=north,half=bottom,shape=outer_left]",
                world.getBlockStateString(new BlockCoord(10, 64, 20)));
    }

    @Test
    void bidirectionalWorldNeighborUpdatePreservesFarSideAndSupportsRollback(@TempDir Path tempDir) {
        FakeWorld world = new FakeWorld();
        // Existing live-world structure west of origin (10, 64, 20):
        // Hop-2 far-side solid wall at x=8
        world.blocks.put(new BlockCoord(8, 64, 20), "minecraft:stone_bricks");
        world.blocks.put(new BlockCoord(8, 64, 21), "minecraft:stone_bricks");
        // Hop-1 existing fence & wall at x=9 (currently connected west=true/low, disconnected east=false/none)
        String origFence = "minecraft:oak_fence[east=false,north=false,south=false,waterlogged=false,west=true]";
        String origWall = "minecraft:stone_brick_wall[east=none,north=none,south=none,up=true,waterlogged=false,west=low]";
        world.blocks.put(new BlockCoord(9, 64, 20), origFence);
        world.blocks.put(new BlockCoord(9, 64, 21), origWall);

        AedixService service = new AedixService(
                AedixConfig.defaults(), world, world, MainThreadDispatcher.direct(), tempDir, () -> 4325
        );
        service.setSceneOrigin(new BlockCoord(10, 64, 20));
        McpToolRegistry registry = new McpToolRegistry(service);

        // Call run_script WITHOUT passing auto_connect (defaults to true!) with include_world_neighbors=true
        JsonObject scriptCall = new JsonObject();
        scriptCall.addProperty("domain", "script");
        scriptCall.addProperty("action", "run_script");
        JsonObject scriptArgs = new JsonObject();
        scriptArgs.addProperty("op_id", "s-bidir");
        scriptArgs.addProperty("layer_id", "extend");
        scriptArgs.addProperty("include_world_neighbors", true);
        scriptArgs.addProperty("script",
                "set(0, 0, 0, \"minecraft:oak_fence\");\n"
                        + "set(0, 0, 1, \"minecraft:stone_brick_wall\");\n");
        scriptCall.add("arguments", scriptArgs);

        Map<String, Object> sRes = registry.callTool("domain_call", scriptCall);
        assertEquals(true, sRes.get("auto_connected"));
        assertEquals(true, sRes.get("include_world_neighbors"));
        assertEquals(true, sRes.get("update_world_neighbors"));
        assertEquals(2, sRes.get("world_neighbors_updated"));

        JsonObject commitScript = new JsonObject();
        commitScript.addProperty("op_id", "c-bidir");
        commitScript.addProperty("preview_id", (String) sRes.get("preview_id"));
        callDomain(registry, "scene", "commit_preview", commitScript);

        // Verify bidirectional connections in committed scene
        Map<BlockCoord, String> merged = service.scene().mergedBlocks();
        String newFence = merged.get(new BlockCoord(0, 0, 0));
        String updatedOldFence = merged.get(new BlockCoord(-1, 0, 0));
        String newWall = merged.get(new BlockCoord(0, 0, 1));
        String updatedOldWall = merged.get(new BlockCoord(-1, 0, 1));

        assertTrue(newFence.contains("west=true"), "New fence should connect west to old fence: " + newFence);
        assertNotNull(updatedOldFence, "Old world fence at (-1,0,0) should be included in bidirectional update");
        assertTrue(updatedOldFence.contains("east=true"), "Old fence should now connect east to new fence: " + updatedOldFence);
        assertTrue(updatedOldFence.contains("west=true"), "Old fence must preserve far-side west=true from Hop-2 world block: " + updatedOldFence);
        assertTrue(updatedOldFence.contains("waterlogged=false"), "Old fence must preserve waterlogged property: " + updatedOldFence);

        assertTrue(newWall.contains("west=low"), "New wall should connect west to old wall: " + newWall);
        assertNotNull(updatedOldWall, "Old world wall at (-1,0,1) should be included in bidirectional update");
        assertTrue(updatedOldWall.contains("east=low"), "Old wall should now connect east to new wall: " + updatedOldWall);
        assertTrue(updatedOldWall.contains("west=low"), "Old wall must preserve far-side west=low from Hop-2 world block: " + updatedOldWall);
        assertTrue(updatedOldWall.contains("up=false"), "Straight E-W wall should drop center post (up=false): " + updatedOldWall);

        // Apply to world and verify both new & old world blocks are updated, then rollback restores old blocks
        Map<String, Object> applyRes = registry.callTool("apply_to_world", new JsonObject());
        assertEquals(4, applyRes.get("queued_blocks"));
        assertTrue(world.getBlockStateString(new BlockCoord(9, 64, 20)).contains("east=true"));
        assertTrue(world.getBlockStateString(new BlockCoord(9, 64, 21)).contains("east=low"));

        String snapId = (String) applyRes.get("snapshot_id");
        JsonObject rbArgs = new JsonObject();
        rbArgs.addProperty("snapshot_id", snapId);
        registry.callTool("rollback_world_build", rbArgs);
        assertEquals(origFence, world.getBlockStateString(new BlockCoord(9, 64, 20)));
        assertEquals(origWall, world.getBlockStateString(new BlockCoord(9, 64, 21)));
        assertEquals("minecraft:air", world.getBlockStateString(new BlockCoord(10, 64, 20)));
    }

    @Test
    void previewVoxelOpsDefaultsAutoConnectTrueWhilePreservingExplicitStates(@TempDir Path tempDir) {
        FakeWorld world = new FakeWorld();
        AedixService service = new AedixService(
                AedixConfig.defaults(), world, world, MainThreadDispatcher.direct(), tempDir, () -> 4325
        );
        McpToolRegistry registry = new McpToolRegistry(service);

        // Omit auto_connect -> defaults to true with preserve_explicit_states=true
        JsonObject previewArgs = new JsonObject();
        previewArgs.addProperty("op_id", "p-default-ac");
        previewArgs.addProperty("layer_id", "stairs");
        JsonArray ops = new JsonArray();
        ops.add(setBlockOp(0, 0, 0, "minecraft:oak_stairs[facing=north,half=bottom]"));
        ops.add(setBlockOp(0, 0, -1, "minecraft:oak_stairs[facing=west,half=bottom]"));
        ops.add(setBlockOp(3, 0, 0, "minecraft:oak_stairs[facing=north,half=bottom,shape=straight]"));
        ops.add(setBlockOp(3, 0, -1, "minecraft:oak_stairs[facing=west,half=bottom]"));
        previewArgs.add("ops", ops);

        Map<String, Object> pRes = callDomain(registry, "scene", "preview_voxel_ops", previewArgs);
        assertEquals(true, pRes.get("auto_connected"));

        JsonObject commitArgs = new JsonObject();
        commitArgs.addProperty("op_id", "c-default-ac");
        commitArgs.addProperty("preview_id", (String) pRes.get("preview_id"));
        callDomain(registry, "scene", "commit_preview", commitArgs);

        assertEquals("minecraft:oak_stairs[facing=north,half=bottom,shape=outer_left]",
                service.scene().mergedBlocks().get(new BlockCoord(0, 0, 0)));
        assertEquals("minecraft:oak_stairs[facing=north,half=bottom,shape=straight]",
                service.scene().mergedBlocks().get(new BlockCoord(3, 0, 0)));
    }

    private static Map<String, Object> callDomain(McpToolRegistry registry, String domain, String action, JsonObject args) {
        JsonObject call = new JsonObject();
        call.addProperty("domain", domain);
        call.addProperty("action", action);
        call.add("arguments", args);
        return registry.callTool("domain_call", call);
    }

    private static JsonObject setBlockOp(int x, int y, int z, String block) {
        JsonObject op = new JsonObject();
        op.addProperty("type", "set_block");
        JsonArray pos = new JsonArray();
        pos.add(x);
        pos.add(y);
        pos.add(z);
        op.add("pos", pos);
        op.addProperty("block", block);
        return op;
    }
}
