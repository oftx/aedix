package io.github.oftx.aedix.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.oftx.aedix.client.AedixClientMod;
import io.github.oftx.aedix.core.AedixService;
import io.github.oftx.aedix.core.hologram.DiffKind;
import io.github.oftx.aedix.core.hologram.HologramSettings;
import io.github.oftx.aedix.core.hologram.HologramSnapshot;
import io.github.oftx.aedix.core.hologram.HologramVoxel;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.scene.VoxelScene;
import io.github.oftx.aedix.core.selection.SelectionState;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.util.ARGB;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.SingleThreadedRandomSource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Litematica-style in-world translucent hologram renderer for Minecraft 26.3.
 * Renders real {@link BlockStateModel} quads with face culling, slice-edge preservation,
 * biome/block tinting, staged-preview differentiation, and real-world diff overlays.
 */
public final class HologramRenderer {

    private static final int FULL_BRIGHT_LIGHT = 0x00F000F0;
    private static final int MAX_OVERLAY_GIZMOS = 512;
    private static final Direction[] DIRECTIONS = Direction.values();

    private static final int STAGED_STROKE_ARGB = 0xEE22D3EE;      // Bright cyan for uncommitted AI previews
    private static final int STAGED_FILL_ARGB = 0x1A22D3EE;
    private static final int WRONG_BLOCK_STROKE_ARGB = 0xEEEF4444; // Red for conflicting real block
    private static final int WRONG_BLOCK_FILL_ARGB = 0x2AEF4444;
    private static final int WRONG_STATE_STROKE_ARGB = 0xEEF59E0B; // Amber for same block, different properties
    private static final int WRONG_STATE_FILL_ARGB = 0x24F59E0B;
    private static final int EXTRA_STROKE_ARGB = 0xDDD946EF;       // Magenta for extra world block

    private static final BlockStateResolver RESOLVER = new BlockStateResolver();
    private static volatile HologramSnapshot cachedSnapshot = HologramSnapshot.EMPTY;

    private HologramRenderer() {
    }

    public static void register() {
        // 1) Batched translucent real block-model pass
        LevelRenderEvents.COLLECT_SUBMITS.register(ctx -> {
            AedixService service = AedixClientMod.service();
            if (service == null) {
                return;
            }
            HologramSettings settings = service.hologram();
            if (!settings.enabled()) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            ClientLevel level = mc.level;
            if (level == null) {
                return;
            }

            HologramSnapshot snapshot = refreshSnapshot(service, settings);
            if (snapshot.isEmpty()) {
                return;
            }

            Vec3 camPos = ctx.levelState().cameraRenderState.pos;
            Frustum frustum = ctx.levelState().cameraRenderState.cullFrustum;
            float alpha = settings.alpha();
            double maxDistSq = (double) settings.maxRenderDistance() * settings.maxRenderDistance();
            BlockStateModelSet modelSet = mc.getModelManager().getBlockStateModelSet();
            BlockColors blockColors = mc.getBlockColors();

            ctx.submitNodeCollector().submitCustomGeometry(
                    ctx.poseStack(),
                    RenderTypes.translucentMovingBlock(),
                    (basePose, consumer) -> renderTranslucentBlocks(
                            basePose, consumer, level, snapshot, settings,
                            modelSet, blockColors, camPos, frustum, maxDistSq, alpha
                    )
            );
        });

        // 2) Lightweight Gizmo overlay pass for uncommitted AI previews & real-world conflicts
        LevelExtractionEvents.END_EXTRACTION.register(ctx -> {
            AedixService service = AedixClientMod.service();
            if (service == null) {
                return;
            }
            HologramSettings settings = service.hologram();
            if (!settings.enabled() || (!settings.diffOverlay() && !settings.showPendingPreviews())) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            ClientLevel level = mc.level;
            if (level == null) {
                return;
            }

            HologramSnapshot snapshot = refreshSnapshot(service, settings);
            if (snapshot.isEmpty()) {
                return;
            }

            Vec3 camPos = mc.gameRenderer.mainCamera().position();
            double maxDistSq = (double) settings.maxRenderDistance() * settings.maxRenderDistance();
            BlockPos.MutableBlockPos mutablePos = new BlockPos.MutableBlockPos();
            int drawn = 0;

            for (HologramVoxel voxel : snapshot.voxels().values()) {
                if (drawn >= MAX_OVERLAY_GIZMOS) {
                    break;
                }
                BlockCoord c = voxel.worldPos();
                double dx = (c.x() + 0.5) - camPos.x;
                double dy = (c.y() + 0.5) - camPos.y;
                double dz = (c.z() + 0.5) - camPos.z;
                if (dx * dx + dy * dy + dz * dz > maxDistSq) {
                    continue;
                }

                mutablePos.set(c.x(), c.y(), c.z());
                BlockState worldState = level.getBlockState(mutablePos);
                BlockState holoState = RESOLVER.resolve(level, voxel.blockState());

                if (settings.diffOverlay()) {
                    DiffKind diff = classifyStateDiff(holoState, worldState);
                    if (diff == DiffKind.WRONG_BLOCK) {
                        drawBlockGizmo(c, 0.004, WRONG_BLOCK_STROKE_ARGB, WRONG_BLOCK_FILL_ARGB, 2.2f);
                        drawn++;
                        continue;
                    } else if (diff == DiffKind.WRONG_STATE) {
                        drawBlockGizmo(c, 0.004, WRONG_STATE_STROKE_ARGB, WRONG_STATE_FILL_ARGB, 2.0f);
                        drawn++;
                        continue;
                    } else if (diff == DiffKind.EXTRA) {
                        drawBlockGizmo(c, 0.004, EXTRA_STROKE_ARGB, 0, 1.8f);
                        drawn++;
                        continue;
                    }
                }

                if (voxel.stagedPreview() && settings.showPendingPreviews() && !holoState.equals(worldState)) {
                    drawBlockGizmo(c, 0.003, STAGED_STROKE_ARGB, STAGED_FILL_ARGB, 2.0f);
                    drawn++;
                }
            }
        });
    }

    public static HologramSnapshot currentSnapshot() {
        return cachedSnapshot;
    }

    public static void clearCaches() {
        cachedSnapshot = HologramSnapshot.EMPTY;
        RESOLVER.clearCache();
    }

    private static HologramSnapshot refreshSnapshot(AedixService service, HologramSettings settings) {
        SelectionState selection = service.selection().snapshot();
        long originVer = service.originVersion();
        long combinedRev = selection.revision() ^ (originVer * 31L);
        VoxelScene scene = service.scene();
        HologramSnapshot current = cachedSnapshot;
        if (current.matches(combinedRev, scene.mutationVersion(), settings.version())) {
            return current;
        }
        BlockCoord origin = service.currentSceneOrigin().orElse(null);
        HologramSnapshot rebuilt = HologramSnapshot.build(selection, origin, originVer, scene, settings);
        cachedSnapshot = rebuilt;
        return rebuilt;
    }

    private static void renderTranslucentBlocks(
            PoseStack.Pose basePose,
            VertexConsumer consumer,
            ClientLevel level,
            HologramSnapshot snapshot,
            HologramSettings settings,
            BlockStateModelSet modelSet,
            BlockColors blockColors,
            Vec3 camPos,
            Frustum frustum,
            double maxDistSq,
            float alpha
    ) {
        PoseStack blockStack = new PoseStack();
        blockStack.last().pose().set(basePose.pose());
        blockStack.last().normal().set(basePose.normal());

        QuadInstance quadInst = new QuadInstance();
        quadInst.setLightCoords(FULL_BRIGHT_LIGHT);
        quadInst.setOverlayCoords(OverlayTexture.NO_OVERLAY);

        RandomSource rand = new SingleThreadedRandomSource(0L);
        List<BlockStateModelPart> parts = new ArrayList<>(4);
        BlockPos.MutableBlockPos mutablePos = new BlockPos.MutableBlockPos();
        Map<BlockCoord, HologramVoxel> voxels = snapshot.voxels();
        int alphaByte = Math.max(20, Math.min(255, Math.round(alpha * 255.0f)));

        for (HologramVoxel voxel : voxels.values()) {
            BlockCoord c = voxel.worldPos();
            double dx = (c.x() + 0.5) - camPos.x;
            double dy = (c.y() + 0.5) - camPos.y;
            double dz = (c.z() + 0.5) - camPos.z;
            if (dx * dx + dy * dy + dz * dz > maxDistSq) {
                continue;
            }
            if (frustum != null && !frustum.isVisible(new AABB(c.x(), c.y(), c.z(), c.x() + 1.0, c.y() + 1.0, c.z() + 1.0))) {
                continue;
            }

            BlockState holoState = RESOLVER.resolve(level, voxel.blockState());
            if (holoState.isAir() || holoState.getRenderShape() != RenderShape.MODEL) {
                continue;
            }

            mutablePos.set(c.x(), c.y(), c.z());
            BlockState worldState = level.getBlockState(mutablePos);
            // Already matches real world — skip ghost rendering just like Litematica
            if (holoState.equals(worldState)) {
                continue;
            }

            BlockStateModel model = modelSet.get(holoState);
            parts.clear();
            rand.setSeed(holoState.getSeed(mutablePos));
            model.collectParts(rand, parts);
            if (parts.isEmpty()) {
                continue;
            }

            boolean colliding = !worldState.isAir();
            blockStack.pushPose();
            blockStack.translate(c.x() - camPos.x, c.y() - camPos.y, c.z() - camPos.z);
            if (colliding) {
                // Slight inset prevents Z-fighting when projecting over an existing world block
                blockStack.translate(0.5f, 0.5f, 0.5f);
                blockStack.scale(0.996f, 0.996f, 0.996f);
                blockStack.translate(-0.5f, -0.5f, -0.5f);
            }

            PoseStack.Pose pose = blockStack.last();
            for (BlockStateModelPart part : parts) {
                for (Direction dir : DIRECTIONS) {
                    List<BakedQuad> quads = part.getQuads(dir);
                    if (quads.isEmpty()) {
                        continue;
                    }
                    if (!shouldRenderFace(level, voxels, settings, c, holoState, dir)) {
                        continue;
                    }
                    emitQuads(pose, consumer, level, blockColors, holoState, mutablePos, quads, quadInst, alphaByte, voxel.stagedPreview());
                }
                List<BakedQuad> unculled = part.getQuads(null);
                if (!unculled.isEmpty()) {
                    emitQuads(pose, consumer, level, blockColors, holoState, mutablePos, unculled, quadInst, alphaByte, voxel.stagedPreview());
                }
            }

            blockStack.popPose();
        }
    }

    private static boolean shouldRenderFace(
            ClientLevel level,
            Map<BlockCoord, HologramVoxel> voxels,
            HologramSettings settings,
            BlockCoord coord,
            BlockState holoState,
            Direction dir
    ) {
        if (settings.isAtSliceEdge(coord.y(), dir.getStepY())) {
            return true;
        }
        BlockCoord neighborCoord = new BlockCoord(
                coord.x() + dir.getStepX(),
                coord.y() + dir.getStepY(),
                coord.z() + dir.getStepZ()
        );
        HologramVoxel neighborVoxel = voxels.get(neighborCoord);
        if (neighborVoxel == null) {
            return true;
        }
        BlockState neighborState = RESOLVER.resolve(level, neighborVoxel.blockState());
        if (neighborState.isAir()) {
            return true;
        }
        return Block.shouldRenderFace(holoState, neighborState, dir);
    }

    private static void emitQuads(
            PoseStack.Pose pose,
            VertexConsumer consumer,
            ClientLevel level,
            BlockColors blockColors,
            BlockState state,
            BlockPos pos,
            List<BakedQuad> quads,
            QuadInstance quadInst,
            int alphaByte,
            boolean stagedPreview
    ) {
        for (BakedQuad quad : quads) {
            float shade = shadeForDirection(quad.direction());
            float r = shade;
            float g = shade;
            float b = shade;

            int tintIndex = quad.materialInfo().tintIndex();
            if (tintIndex != -1) {
                BlockTintSource tintSource = blockColors.getTintSource(state, tintIndex);
                if (tintSource != null) {
                    int tint = tintSource.colorInWorld(state, level, pos);
                    if (tint != -1) {
                        r *= ((tint >> 16) & 0xFF) / 255.0f;
                        g *= ((tint >> 8) & 0xFF) / 255.0f;
                        b *= (tint & 0xFF) / 255.0f;
                    }
                }
            }

            if (stagedPreview) {
                // Subtle cool cyan lift for uncommitted preview blocks
                r *= 0.86f;
                g = Math.min(1.0f, g * 1.04f);
                b = Math.min(1.0f, b * 1.12f);
            }

            int argb = ARGB.color(
                    alphaByte,
                    Math.round(r * 255.0f),
                    Math.round(g * 255.0f),
                    Math.round(b * 255.0f)
            );
            quadInst.setColor(argb);
            consumer.putBakedQuad(pose, quad, quadInst);
        }
    }

    private static float shadeForDirection(Direction dir) {
        if (dir == null) {
            return 0.92f;
        }
        return switch (dir) {
            case UP -> 1.0f;
            case NORTH, SOUTH -> 0.84f;
            case EAST, WEST -> 0.70f;
            case DOWN -> 0.58f;
        };
    }

    private static DiffKind classifyStateDiff(BlockState holoState, BlockState worldState) {
        boolean holoAir = holoState == null || holoState.isAir();
        boolean worldAir = worldState == null || worldState.isAir() || worldState.is(Blocks.AIR);
        if (holoAir && worldAir) {
            return DiffKind.MATCH;
        }
        if (holoAir) {
            return DiffKind.EXTRA;
        }
        if (worldAir) {
            return DiffKind.MISSING;
        }
        if (holoState.equals(worldState)) {
            return DiffKind.MATCH;
        }
        if (holoState.getBlock() == worldState.getBlock()) {
            return DiffKind.WRONG_STATE;
        }
        return DiffKind.WRONG_BLOCK;
    }

    private static void drawBlockGizmo(BlockCoord c, double expand, int strokeArgb, int fillArgb, float width) {
        AABB box = new AABB(
                c.x() - expand, c.y() - expand, c.z() - expand,
                c.x() + 1.0 + expand, c.y() + 1.0 + expand, c.z() + 1.0 + expand
        );
        GizmoStyle style = fillArgb != 0
                ? GizmoStyle.strokeAndFill(strokeArgb, width, fillArgb)
                : GizmoStyle.stroke(strokeArgb, width);
        Gizmos.cuboid(box, style);
    }
}
