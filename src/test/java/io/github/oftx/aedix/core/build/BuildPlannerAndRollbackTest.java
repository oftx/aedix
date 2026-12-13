package io.github.oftx.aedix.core.build;

import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixService;
import io.github.oftx.aedix.core.MainThreadDispatcher;
import io.github.oftx.aedix.core.config.AedixConfig;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.scene.VoxelOp;
import io.github.oftx.aedix.world.WorldBuilder;
import io.github.oftx.aedix.world.WorldReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BuildPlannerAndRollbackTest {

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
    void buildsBottomUpSkipsMatchingAndRollsBackCleanly(@TempDir Path tempDir) {
        FakeWorld world = new FakeWorld();
        // Existing world has stone_bricks at (10,64,20) (already matching) and sand at (11,64,20) (will be replaced)
        world.blocks.put(new BlockCoord(10, 64, 20), "minecraft:stone_bricks");
        world.blocks.put(new BlockCoord(11, 64, 20), "minecraft:sand");

        AedixService service = new AedixService(
                AedixConfig.defaults(), world, world, MainThreadDispatcher.direct(), tempDir, () -> 4325
        );
        service.selection().setPos1(new BlockCoord(10, 64, 20));
        service.selection().setPos2(new BlockCoord(15, 70, 25));

        Map<String, Object> p = service.scene().previewOps("op-p1", 0L, "walls", false, List.of(
                new VoxelOp.SetBlock(new BlockCoord(0, 2, 0), "minecraft:lantern[hanging=false]"),
                new VoxelOp.SetBlock(new BlockCoord(0, 0, 0), "minecraft:stone_bricks"),
                new VoxelOp.SetBlock(new BlockCoord(1, 0, 0), "minecraft:oak_planks")
        ), service.selection().snapshot());
        service.scene().commitPreview("op-c1", (String) p.get("preview_id"), 0L, service.selection().snapshot());

        Map<String, Object> applyRes = service.applyToWorld(1L, 16);
        assertEquals(2, applyRes.get("queued_blocks"));
        assertEquals(1, applyRes.get("skipped_matching"));
        String snapId = (String) applyRes.get("snapshot_id");
        assertFalse(snapId.isBlank());

        // Verify bottom-up ordering: Y=64 comes before Y=66
        assertEquals(64, world.lastSubmitted.get(0).worldPos().y());
        assertEquals(66, world.lastSubmitted.get(1).worldPos().y());
        assertEquals("minecraft:oak_planks", world.getBlockStateString(new BlockCoord(11, 64, 20)));
        assertEquals("minecraft:lantern[hanging=false]", world.getBlockStateString(new BlockCoord(10, 66, 20)));

        // Rollback restores exact pre-build state
        Map<String, Object> rbRes = service.rollbackWorldBuild(snapId, 16);
        assertEquals(2, rbRes.get("restored_blocks"));
        assertEquals("minecraft:sand", world.getBlockStateString(new BlockCoord(11, 64, 20)));
        assertEquals("minecraft:air", world.getBlockStateString(new BlockCoord(10, 66, 20)));
        assertEquals("minecraft:stone_bricks", world.getBlockStateString(new BlockCoord(10, 64, 20)));
    }

    @Test
    void rejectsBuildOutsideWriteLock(@TempDir Path tempDir) {
        FakeWorld world = new FakeWorld();
        AedixService service = new AedixService(
                AedixConfig.defaults(), world, world, MainThreadDispatcher.direct(), tempDir, () -> 4325
        );
        service.selection().setPos1(new BlockCoord(0, 64, 0));
        service.selection().setPos2(new BlockCoord(5, 70, 5));

        Map<String, Object> p = service.scene().previewOps("op-p1", 0L, "walls", false,
                List.of(new VoxelOp.SetBlock(new BlockCoord(4, 0, 4), "minecraft:stone")),
                service.selection().snapshot());
        service.scene().commitPreview("op-c1", (String) p.get("preview_id"), 0L, service.selection().snapshot());

        // Tighten write-lock after commit
        service.selection().setWriteLock(io.github.oftx.aedix.core.model.RegionBox.fromCorners(
                new BlockCoord(0, 64, 0), new BlockCoord(2, 66, 2)));

        AedixException ex = assertThrows(AedixException.class, () -> service.applyToWorld(1L, 8));
        assertEquals(AedixException.ErrorCode.WRITE_LOCKED, ex.code());
    }
}
