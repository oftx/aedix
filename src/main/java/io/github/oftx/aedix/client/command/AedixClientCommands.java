package io.github.oftx.aedix.client.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import io.github.oftx.aedix.world.WorldBuilder.BuildJobStatus;
import io.github.oftx.aedix.client.AedixClientMod;
import io.github.oftx.aedix.client.render.HologramRenderer;
import io.github.oftx.aedix.client.ui.PreviewStageScreen;
import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.hologram.HologramSettings;
import io.github.oftx.aedix.core.hologram.HologramSnapshot;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.core.palette.PaletteService;
import io.github.oftx.aedix.core.scene.SceneSummary;
import io.github.oftx.aedix.core.selection.SelectionState;
import io.github.oftx.aedix.core.terrain.TerrainSnapshot;
import io.github.oftx.aedix.mcp.McpServerHost;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Pure client-side {@code /aedix} commands for selection, write-lock, terrain inspection, scene status, and MCP control.
 */
public final class AedixClientCommands {

    private AedixClientCommands() {
    }

    public static void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                dispatcher.register(ClientCommands.literal("aedix")
                        .then(ClientCommands.literal("pos1")
                                .executes(ctx -> setCorner(ctx.getSource(), true, resolveTargetOrFeet(ctx.getSource())))
                                .then(ClientCommands.argument("x", IntegerArgumentType.integer())
                                        .then(ClientCommands.argument("y", IntegerArgumentType.integer())
                                                .then(ClientCommands.argument("z", IntegerArgumentType.integer())
                                                        .executes(ctx -> setCorner(
                                                                ctx.getSource(),
                                                                true,
                                                                new BlockCoord(
                                                                        IntegerArgumentType.getInteger(ctx, "x"),
                                                                        IntegerArgumentType.getInteger(ctx, "y"),
                                                                        IntegerArgumentType.getInteger(ctx, "z")
                                                                )))))))
                        .then(ClientCommands.literal("pos2")
                                .executes(ctx -> setCorner(ctx.getSource(), false, resolveTargetOrFeet(ctx.getSource())))
                                .then(ClientCommands.argument("x", IntegerArgumentType.integer())
                                        .then(ClientCommands.argument("y", IntegerArgumentType.integer())
                                                .then(ClientCommands.argument("z", IntegerArgumentType.integer())
                                                        .executes(ctx -> setCorner(
                                                                ctx.getSource(),
                                                                false,
                                                                new BlockCoord(
                                                                        IntegerArgumentType.getInteger(ctx, "x"),
                                                                        IntegerArgumentType.getInteger(ctx, "y"),
                                                                        IntegerArgumentType.getInteger(ctx, "z")
                                                                )))))))
                        .then(ClientCommands.literal("lock")
                                .executes(ctx -> lockFull(ctx.getSource()))
                                .then(ClientCommands.argument("x1", IntegerArgumentType.integer())
                                        .then(ClientCommands.argument("y1", IntegerArgumentType.integer())
                                                .then(ClientCommands.argument("z1", IntegerArgumentType.integer())
                                                        .then(ClientCommands.argument("x2", IntegerArgumentType.integer())
                                                                .then(ClientCommands.argument("y2", IntegerArgumentType.integer())
                                                                        .then(ClientCommands.argument("z2", IntegerArgumentType.integer())
                                                                                .executes(ctx -> lockSubRegion(
                                                                                        ctx.getSource(),
                                                                                        RegionBox.fromCorners(
                                                                                                new BlockCoord(
                                                                                                        IntegerArgumentType.getInteger(ctx, "x1"),
                                                                                                        IntegerArgumentType.getInteger(ctx, "y1"),
                                                                                                        IntegerArgumentType.getInteger(ctx, "z1")
                                                                                                ),
                                                                                                new BlockCoord(
                                                                                                        IntegerArgumentType.getInteger(ctx, "x2"),
                                                                                                        IntegerArgumentType.getInteger(ctx, "y2"),
                                                                                                        IntegerArgumentType.getInteger(ctx, "z2")
                                                                                                )
                                                                                        )
                                                                                )))))))))
                        .then(ClientCommands.literal("unlock")
                                .executes(ctx -> unlock(ctx.getSource())))
                        .then(ClientCommands.literal("clear")
                                .executes(ctx -> clear(ctx.getSource())))
                        .then(ClientCommands.literal("info")
                                .executes(ctx -> info(ctx.getSource())))
                        .then(ClientCommands.literal("terrain")
                                .executes(ctx -> terrain(ctx.getSource())))
                        .then(ClientCommands.literal("scene")
                                .executes(ctx -> sceneInfo(ctx.getSource()))
                                .then(ClientCommands.literal("clear")
                                        .executes(ctx -> sceneClear(ctx.getSource()))))
                        .then(ClientCommands.literal("holo")
                                .executes(ctx -> holoStatus(ctx.getSource()))
                                .then(ClientCommands.literal("on")
                                        .executes(ctx -> holoSetEnabled(ctx.getSource(), true)))
                                .then(ClientCommands.literal("off")
                                        .executes(ctx -> holoSetEnabled(ctx.getSource(), false)))
                                .then(ClientCommands.literal("toggle")
                                        .executes(ctx -> holoToggle(ctx.getSource())))
                                .then(ClientCommands.literal("status")
                                        .executes(ctx -> holoStatus(ctx.getSource())))
                                .then(ClientCommands.literal("alpha")
                                        .then(ClientCommands.argument("value", FloatArgumentType.floatArg(0.10f, 1.0f))
                                                .executes(ctx -> holoAlpha(ctx.getSource(), FloatArgumentType.getFloat(ctx, "value")))))
                                .then(ClientCommands.literal("slice")
                                        .then(ClientCommands.literal("off")
                                                .executes(ctx -> holoSliceOff(ctx.getSource())))
                                        .then(ClientCommands.literal("here")
                                                .executes(ctx -> holoSliceSingle(ctx.getSource(), ctx.getSource().getPlayer().blockPosition().getY())))
                                        .then(ClientCommands.literal("below")
                                                .executes(ctx -> holoSliceBelow(ctx.getSource(), ctx.getSource().getPlayer().blockPosition().getY()))
                                                .then(ClientCommands.argument("y", IntegerArgumentType.integer())
                                                        .executes(ctx -> holoSliceBelow(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "y")))))
                                        .then(ClientCommands.argument("y", IntegerArgumentType.integer())
                                                .executes(ctx -> holoSliceSingle(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "y")))))
                                .then(ClientCommands.literal("diff")
                                        .then(ClientCommands.literal("on")
                                                .executes(ctx -> holoDiff(ctx.getSource(), true)))
                                        .then(ClientCommands.literal("off")
                                                .executes(ctx -> holoDiff(ctx.getSource(), false))))
                                .then(ClientCommands.literal("preview")
                                        .then(ClientCommands.literal("on")
                                                .executes(ctx -> holoPreview(ctx.getSource(), true)))
                                        .then(ClientCommands.literal("off")
                                                .executes(ctx -> holoPreview(ctx.getSource(), false)))))
                        .then(ClientCommands.literal("export")
                                .then(ClientCommands.argument("name", StringArgumentType.word())
                                        .executes(ctx -> exportSchematic(ctx.getSource(), StringArgumentType.getString(ctx, "name")))))
                        .then(ClientCommands.literal("import")
                                .then(ClientCommands.literal("world")
                                        .executes(ctx -> importWorldSelection(ctx.getSource())))
                                .then(ClientCommands.argument("name", StringArgumentType.word())
                                        .executes(ctx -> importSchematic(ctx.getSource(), StringArgumentType.getString(ctx, "name")))))
                        .then(ClientCommands.literal("rotate")
                                .executes(ctx -> rotateScene(ctx.getSource(), 90))
                                .then(ClientCommands.argument("degrees", IntegerArgumentType.integer())
                                        .executes(ctx -> rotateScene(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "degrees")))))
                        .then(ClientCommands.literal("mirror")
                                .then(ClientCommands.literal("x")
                                        .executes(ctx -> mirrorScene(ctx.getSource(), "x")))
                                .then(ClientCommands.literal("z")
                                        .executes(ctx -> mirrorScene(ctx.getSource(), "z"))))
                        .then(ClientCommands.literal("bill")
                                .executes(ctx -> showMaterialBill(ctx.getSource())))
                        .then(ClientCommands.literal("build")
                                .executes(ctx -> applyBuild(ctx.getSource(), null))
                                .then(ClientCommands.literal("status")
                                        .executes(ctx -> buildStatus(ctx.getSource())))
                                .then(ClientCommands.literal("cancel")
                                        .executes(ctx -> buildCancel(ctx.getSource())))
                                .then(ClientCommands.literal("speed")
                                        .executes(ctx -> buildSpeedStatus(ctx.getSource()))
                                        .then(ClientCommands.argument("commandsPerTick", IntegerArgumentType.integer(1, 64))
                                                .executes(ctx -> buildSetSpeed(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "commandsPerTick"), 1))
                                                .then(ClientCommands.argument("tickInterval", IntegerArgumentType.integer(1, 20))
                                                        .executes(ctx -> buildSetSpeed(
                                                                ctx.getSource(),
                                                                IntegerArgumentType.getInteger(ctx, "commandsPerTick"),
                                                                IntegerArgumentType.getInteger(ctx, "tickInterval")
                                                        )))))
                                .then(ClientCommands.argument("rate", IntegerArgumentType.integer(1, 64))
                                        .executes(ctx -> applyBuild(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "rate")))))
                        .then(ClientCommands.literal("rollback")
                                .executes(ctx -> rollbackBuild(ctx.getSource(), null))
                                .then(ClientCommands.argument("snapshotId", StringArgumentType.word())
                                        .executes(ctx -> rollbackBuild(ctx.getSource(), StringArgumentType.getString(ctx, "snapshotId")))))
                        .then(ClientCommands.literal("fillbox")
                                .then(ClientCommands.literal("selection")
                                        .executes(ctx -> fillSelectionBox(ctx.getSource(), "minecraft:air"))
                                        .then(ClientCommands.argument("block", StringArgumentType.greedyString())
                                                .executes(ctx -> fillSelectionBox(ctx.getSource(), StringArgumentType.getString(ctx, "block")))))
                                .then(ClientCommands.argument("x1", IntegerArgumentType.integer())
                                        .then(ClientCommands.argument("y1", IntegerArgumentType.integer())
                                                .then(ClientCommands.argument("z1", IntegerArgumentType.integer())
                                                        .then(ClientCommands.argument("x2", IntegerArgumentType.integer())
                                                                .then(ClientCommands.argument("y2", IntegerArgumentType.integer())
                                                                        .then(ClientCommands.argument("z2", IntegerArgumentType.integer())
                                                                                .executes(ctx -> fillCoordsBox(
                                                                                        ctx.getSource(),
                                                                                        IntegerArgumentType.getInteger(ctx, "x1"),
                                                                                        IntegerArgumentType.getInteger(ctx, "y1"),
                                                                                        IntegerArgumentType.getInteger(ctx, "z1"),
                                                                                        IntegerArgumentType.getInteger(ctx, "x2"),
                                                                                        IntegerArgumentType.getInteger(ctx, "y2"),
                                                                                        IntegerArgumentType.getInteger(ctx, "z2"),
                                                                                        "minecraft:air"
                                                                                ))
                                                                                .then(ClientCommands.argument("block", StringArgumentType.greedyString())
                                                                                        .executes(ctx -> fillCoordsBox(
                                                                                                ctx.getSource(),
                                                                                                IntegerArgumentType.getInteger(ctx, "x1"),
                                                                                                IntegerArgumentType.getInteger(ctx, "y1"),
                                                                                                IntegerArgumentType.getInteger(ctx, "z1"),
                                                                                                IntegerArgumentType.getInteger(ctx, "x2"),
                                                                                                IntegerArgumentType.getInteger(ctx, "y2"),
                                                                                                IntegerArgumentType.getInteger(ctx, "z2"),
                                                                                                StringArgumentType.getString(ctx, "block")
                                                                                        ))))))))))
                        .then(ClientCommands.literal("origin")
                                .executes(ctx -> showOrigin(ctx.getSource()))
                                .then(ClientCommands.argument("x", IntegerArgumentType.integer())
                                        .then(ClientCommands.argument("y", IntegerArgumentType.integer())
                                                .then(ClientCommands.argument("z", IntegerArgumentType.integer())
                                                        .executes(ctx -> setOrigin(ctx.getSource(), new BlockCoord(
                                                                IntegerArgumentType.getInteger(ctx, "x"),
                                                                IntegerArgumentType.getInteger(ctx, "y"),
                                                                IntegerArgumentType.getInteger(ctx, "z")
                                                        )))))))
                        .then(ClientCommands.literal("move")
                                .then(ClientCommands.literal("here")
                                        .executes(ctx -> setOrigin(ctx.getSource(), resolveTargetOrFeet(ctx.getSource()))))
                                .then(ClientCommands.argument("dx", IntegerArgumentType.integer())
                                        .then(ClientCommands.argument("dy", IntegerArgumentType.integer())
                                                .then(ClientCommands.argument("dz", IntegerArgumentType.integer())
                                                        .executes(ctx -> moveOriginBy(ctx.getSource(),
                                                                IntegerArgumentType.getInteger(ctx, "dx"),
                                                                IntegerArgumentType.getInteger(ctx, "dy"),
                                                                IntegerArgumentType.getInteger(ctx, "dz")
                                                        ))))))
                        .then(ClientCommands.literal("preview")
                                .executes(ctx -> openPreviewStage(ctx.getSource())))
                        .then(ClientCommands.literal("mcp")
                                .then(ClientCommands.literal("start")
                                        .executes(ctx -> mcpStart(ctx.getSource())))
                                .then(ClientCommands.literal("stop")
                                        .executes(ctx -> mcpStop(ctx.getSource())))
                                .then(ClientCommands.literal("status")
                                        .executes(ctx -> mcpStatus(ctx.getSource())))
                                .then(ClientCommands.literal("copy")
                                        .executes(ctx -> mcpCopy(ctx.getSource())))
                                .then(ClientCommands.literal("auth")
                                        .then(ClientCommands.literal("on")
                                                .executes(ctx -> mcpToken(ctx.getSource())))
                                        .then(ClientCommands.literal("off")
                                                .executes(ctx -> mcpAuthOff(ctx.getSource()))))
                                .then(ClientCommands.literal("token")
                                        .executes(ctx -> mcpToken(ctx.getSource())))
                                .then(ClientCommands.literal("revoke")
                                        .executes(ctx -> mcpRevoke(ctx.getSource()))))
                ));
    }

    private static BlockCoord resolveTargetOrFeet(FabricClientCommandSource source) {
        Minecraft mc = source.getClient();
        HitResult hit = mc.hitResult;
        if (hit instanceof BlockHitResult blockHit && hit.getType() == HitResult.Type.BLOCK) {
            BlockPos pos = blockHit.getBlockPos();
            return new BlockCoord(pos.getX(), pos.getY(), pos.getZ());
        }
        BlockPos feet = source.getPlayer().blockPosition();
        return new BlockCoord(feet.getX(), feet.getY(), feet.getZ());
    }

    private static int setCorner(FabricClientCommandSource source, boolean first, BlockCoord coord) {
        try {
            SelectionState state = first
                    ? AedixClientMod.service().selection().setPos1(coord)
                    : AedixClientMod.service().selection().setPos2(coord);
            String label = first ? "pos1" : "pos2";
            StringBuilder msg = new StringBuilder("[Aedix] Set " + label + " = " + formatCoord(coord));
            state.region().ifPresent(r -> msg.append(" | Region: ")
                    .append(r.sizeX()).append("x").append(r.sizeY()).append("x").append(r.sizeZ())
                    .append(" (").append(r.volume()).append(" blocks)"));
            source.sendFeedback(Component.literal(msg.toString()).withStyle(ChatFormatting.GREEN));
            return Command.SINGLE_SUCCESS;
        } catch (IllegalArgumentException | IllegalStateException ex) {
            source.sendError(Component.literal("[Aedix] " + ex.getMessage()));
            return 0;
        }
    }

    private static int lockFull(FabricClientCommandSource source) {
        try {
            SelectionState state = AedixClientMod.service().selection().lockFullSelection();
            RegionBox lock = state.writeLock().orElseThrow();
            source.sendFeedback(Component.literal("[Aedix] Write-lock set to full selection: "
                    + formatBox(lock)).withStyle(ChatFormatting.GOLD));
            return Command.SINGLE_SUCCESS;
        } catch (IllegalArgumentException | IllegalStateException ex) {
            source.sendError(Component.literal("[Aedix] " + ex.getMessage()));
            return 0;
        }
    }

    private static int lockSubRegion(FabricClientCommandSource source, RegionBox lockBox) {
        try {
            AedixClientMod.service().selection().setWriteLock(lockBox);
            source.sendFeedback(Component.literal("[Aedix] Write-lock set to sub-region: "
                    + formatBox(lockBox)).withStyle(ChatFormatting.GOLD));
            return Command.SINGLE_SUCCESS;
        } catch (IllegalArgumentException | IllegalStateException ex) {
            source.sendError(Component.literal("[Aedix] " + ex.getMessage()));
            return 0;
        }
    }

    private static int unlock(FabricClientCommandSource source) {
        AedixClientMod.service().selection().clearWriteLock();
        source.sendFeedback(Component.literal("[Aedix] Write-lock cleared.").withStyle(ChatFormatting.YELLOW));
        return Command.SINGLE_SUCCESS;
    }

    private static int clear(FabricClientCommandSource source) {
        AedixClientMod.service().selection().clearAll();
        source.sendFeedback(Component.literal("[Aedix] Selection and write-lock cleared.").withStyle(ChatFormatting.YELLOW));
        return Command.SINGLE_SUCCESS;
    }

    private static int showOrigin(FabricClientCommandSource source) {
        var origin = AedixClientMod.service().currentSceneOrigin();
        if (origin.isEmpty()) {
            source.sendFeedback(Component.literal("[Aedix] Scene origin not set yet (will auto-anchor at crosshair/feet on first build).")
                    .withStyle(ChatFormatting.GRAY));
        } else {
            source.sendFeedback(Component.literal("[Aedix] Scene origin = " + formatCoord(origin.get()))
                    .withStyle(ChatFormatting.AQUA));
        }
        return Command.SINGLE_SUCCESS;
    }

    private static int setOrigin(FabricClientCommandSource source, BlockCoord coord) {
        try {
            BlockCoord applied = AedixClientMod.service().setSceneOrigin(coord);
            source.sendFeedback(Component.literal("[Aedix] Moved scene origin to " + formatCoord(applied))
                    .withStyle(ChatFormatting.GREEN));
            return Command.SINGLE_SUCCESS;
        } catch (AedixException ex) {
            source.sendError(Component.literal("[Aedix] " + ex.getMessage()));
            return 0;
        }
    }

    private static int moveOriginBy(FabricClientCommandSource source, int dx, int dy, int dz) {
        try {
            BlockCoord applied = AedixClientMod.service().moveSceneOriginBy(dx, dy, dz);
            source.sendFeedback(Component.literal("[Aedix] Shifted scene origin by (" + dx + ", " + dy + ", " + dz + ") -> " + formatCoord(applied))
                    .withStyle(ChatFormatting.GREEN));
            return Command.SINGLE_SUCCESS;
        } catch (AedixException ex) {
            source.sendError(Component.literal("[Aedix] " + ex.getMessage()));
            return 0;
        }
    }

    private static int info(FabricClientCommandSource source) {
        var service = AedixClientMod.service();
        SelectionState state = service.selection().snapshot();
        StringBuilder sb = new StringBuilder("[Aedix] mode=")
                .append(state.region().isEmpty() ? "FREEFORM" : "CONSTRAINED");
        service.currentSceneOrigin().ifPresentOrElse(
                c -> sb.append(" | origin=").append(formatCoord(c)),
                () -> sb.append(" | origin=auto")
        );
        state.pos1().ifPresent(c -> sb.append(" | pos1=").append(formatCoord(c)));
        state.pos2().ifPresent(c -> sb.append(" | pos2=").append(formatCoord(c)));
        state.region().ifPresent(r -> sb.append(" | bounds=")
                .append(r.sizeX()).append("x").append(r.sizeY()).append("x").append(r.sizeZ())
                .append(" (").append(r.volume()).append(")"));
        state.writeLock().ifPresent(l -> sb.append(" | lock=").append(formatBox(l)));
        source.sendFeedback(Component.literal(sb.toString()).withStyle(ChatFormatting.AQUA));
        return Command.SINGLE_SUCCESS;
    }

    private static int terrain(FabricClientCommandSource source) {
        try {
            TerrainSnapshot snap = AedixClientMod.service().sampleActiveSiteTerrain();
            String topBlocks = snap.surfaceBlockCounts().entrySet().stream()
                    .limit(5)
                    .map(e -> shortBlockName(e.getKey()) + ":" + e.getValue())
                    .collect(Collectors.joining(", "));
            String groundRange = snap.groundColumns() == 0
                    ? "none"
                    : snap.minGroundY() + ".." + snap.maxGroundY() + " (span " + snap.slopeSpan() + ")";
            String msg = "[Aedix Terrain] dim=" + snap.dimensionId()
                    + " | area=" + snap.region().sizeX() + "x" + snap.region().sizeZ()
                    + " | groundY=" + groundRange
                    + " | waterCols=" + snap.waterColumns()
                    + " | vegFiltered=" + snap.vegetationFilteredCount()
                    + (topBlocks.isEmpty() ? "" : " | top=[" + topBlocks + "]");
            source.sendFeedback(Component.literal(msg).withStyle(ChatFormatting.AQUA));
            return Command.SINGLE_SUCCESS;
        } catch (AedixException | IllegalStateException ex) {
            source.sendError(Component.literal("[Aedix] " + ex.getMessage()));
            return 0;
        }
    }

    private static int sceneInfo(FabricClientCommandSource source) {
        SceneSummary s = AedixClientMod.service().scene().summary();
        String msg = "[Aedix Scene] rev=" + s.revision()
                + " | layers=" + s.layerIds()
                + " | voxels=" + s.totalVoxels()
                + " | undo=" + s.undoDepth()
                + " | redo=" + s.redoDepth()
                + " | pendingPreviews=" + s.pendingPreviewIds().size();
        source.sendFeedback(Component.literal(msg).withStyle(ChatFormatting.AQUA));
        return Command.SINGLE_SUCCESS;
    }

    private static int sceneClear(FabricClientCommandSource source) {
        var scene = AedixClientMod.service().scene();
        SceneSummary before = scene.summary();
        if (before.totalVoxels() == 0 && before.pendingPreviewIds().isEmpty()) {
            source.sendFeedback(Component.literal("[Aedix Scene] Scene is already empty.").withStyle(ChatFormatting.GRAY));
            return Command.SINGLE_SUCCESS;
        }
        Map<String, Object> res = scene.clear("client-clear-" + System.nanoTime(), null);
        String msg = "[Aedix Scene] Cleared " + before.totalVoxels() + " voxels and "
                + before.pendingPreviewIds().size() + " pending previews (rev=" + res.get("scene_revision") + ").";
        source.sendFeedback(Component.literal(msg).withStyle(ChatFormatting.YELLOW));
        return Command.SINGLE_SUCCESS;
    }

    private static int openPreviewStage(FabricClientCommandSource source) {
        Minecraft mc = source.getClient();
        mc.execute(() -> mc.setScreenAndShow(new PreviewStageScreen()));
        return Command.SINGLE_SUCCESS;
    }

    private static int mcpStart(FabricClientCommandSource source) {
        McpServerHost host = AedixClientMod.mcpServer();
        try {
            host.start();
            source.sendFeedback(Component.literal("[Aedix MCP] Running at " + host.endpointUrl()
                    + (host.hasAuthToken() ? " (Bearer auth ON)" : " (open localhost, no token required)")).withStyle(ChatFormatting.GREEN));
            return Command.SINGLE_SUCCESS;
        } catch (RuntimeException ex) {
            source.sendError(Component.literal("[Aedix MCP] Failed to start: " + ex.getMessage()));
            return 0;
        }
    }

    private static int mcpStop(FabricClientCommandSource source) {
        McpServerHost host = AedixClientMod.mcpServer();
        host.stop();
        source.sendFeedback(Component.literal("[Aedix MCP] Stopped and revoked any session token.")
                .withStyle(ChatFormatting.YELLOW));
        return Command.SINGLE_SUCCESS;
    }

    private static int mcpStatus(FabricClientCommandSource source) {
        McpServerHost host = AedixClientMod.mcpServer();
        String status = host.isRunning()
                ? "RUNNING at " + host.endpointUrl() + (host.hasAuthToken() ? " (Bearer auth ON)" : " (open localhost, no token required)")
                : "STOPPED (" + host.endpointUrl() + ")";
        source.sendFeedback(Component.literal("[Aedix MCP] " + status).withStyle(ChatFormatting.AQUA));
        return Command.SINGLE_SUCCESS;
    }

    private static int mcpCopy(FabricClientCommandSource source) {
        McpServerHost host = AedixClientMod.mcpServer();
        if (!host.isRunning()) {
            host.start();
        }
        String snippet = "MCP URL: " + host.endpointUrl();
        source.getClient().keyboardHandler.setClipboard(snippet);
        source.sendFeedback(Component.literal("[Aedix MCP] Copied endpoint URL to clipboard"
                + (host.hasAuthToken() ? " (Bearer auth is currently ON; run /aedix mcp auth off to disable)." : " (open localhost, no token required).")) 
                .withStyle(ChatFormatting.GREEN));
        return Command.SINGLE_SUCCESS;
    }

    private static int mcpAuthOff(FabricClientCommandSource source) {
        AedixClientMod.mcpServer().revokeSessionToken();
        var service = AedixClientMod.service();
        if (service.config().mcpRequireAuth()) {
            service.updateConfig(service.config().withMcpRequireAuth(false));
        }
        source.sendFeedback(Component.literal("[Aedix MCP] Auth disabled (open localhost, no token required).")
                .withStyle(ChatFormatting.YELLOW));
        return Command.SINGLE_SUCCESS;
    }

    private static int mcpToken(FabricClientCommandSource source) {
        McpServerHost host = AedixClientMod.mcpServer();
        if (!host.isRunning()) {
            host.start();
        }
        String token = host.issueSessionToken();
        String snippet = "MCP URL: " + host.endpointUrl() + "\nAuthorization: Bearer " + token;
        source.getClient().keyboardHandler.setClipboard(snippet);
        source.sendFeedback(Component.literal("[Aedix MCP] Enabled Bearer auth for this session and copied endpoint + header to clipboard.")
                .withStyle(ChatFormatting.GREEN));
        return Command.SINGLE_SUCCESS;
    }

    private static int mcpRevoke(FabricClientCommandSource source) {
        AedixClientMod.mcpServer().revokeSessionToken();
        source.sendFeedback(Component.literal("[Aedix MCP] Revoked temporary session token (back to no-token localhost unless mcpRequireAuth is enabled).")
                .withStyle(ChatFormatting.YELLOW));
        return Command.SINGLE_SUCCESS;
    }

    private static int holoSetEnabled(FabricClientCommandSource source, boolean enabled) {
        AedixClientMod.service().hologram().setEnabled(enabled);
        source.sendFeedback(Component.literal("[Aedix Holo] Projection " + (enabled ? "ENABLED" : "DISABLED"))
                .withStyle(enabled ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
        return Command.SINGLE_SUCCESS;
    }

    private static int holoToggle(FabricClientCommandSource source) {
        boolean enabled = AedixClientMod.service().hologram().toggle();
        source.sendFeedback(Component.literal("[Aedix Holo] Projection " + (enabled ? "ENABLED" : "DISABLED"))
                .withStyle(enabled ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
        return Command.SINGLE_SUCCESS;
    }

    private static int holoAlpha(FabricClientCommandSource source, float alpha) {
        HologramSettings h = AedixClientMod.service().hologram();
        h.setAlpha(alpha);
        source.sendFeedback(Component.literal(String.format("[Aedix Holo] Alpha set to %.2f", h.alpha()))
                .withStyle(ChatFormatting.AQUA));
        return Command.SINGLE_SUCCESS;
    }

    private static int holoSliceOff(FabricClientCommandSource source) {
        AedixClientMod.service().hologram().setSliceAll();
        source.sendFeedback(Component.literal("[Aedix Holo] Slice mode: ALL layers").withStyle(ChatFormatting.AQUA));
        return Command.SINGLE_SUCCESS;
    }

    private static int holoSliceSingle(FabricClientCommandSource source, int y) {
        AedixClientMod.service().hologram().setSliceSingleY(y);
        source.sendFeedback(Component.literal("[Aedix Holo] Slice mode: SINGLE_Y = " + y).withStyle(ChatFormatting.AQUA));
        return Command.SINGLE_SUCCESS;
    }

    private static int holoSliceBelow(FabricClientCommandSource source, int y) {
        AedixClientMod.service().hologram().setSliceBelowY(y);
        source.sendFeedback(Component.literal("[Aedix Holo] Slice mode: BELOW_Y <= " + y).withStyle(ChatFormatting.AQUA));
        return Command.SINGLE_SUCCESS;
    }

    private static int holoDiff(FabricClientCommandSource source, boolean enabled) {
        AedixClientMod.service().hologram().setDiffOverlay(enabled);
        source.sendFeedback(Component.literal("[Aedix Holo] World diff overlay " + (enabled ? "ON" : "OFF"))
                .withStyle(ChatFormatting.AQUA));
        return Command.SINGLE_SUCCESS;
    }

    private static int holoPreview(FabricClientCommandSource source, boolean enabled) {
        AedixClientMod.service().hologram().setShowPendingPreviews(enabled);
        source.sendFeedback(Component.literal("[Aedix Holo] Pending AI preview overlay " + (enabled ? "ON" : "OFF"))
                .withStyle(ChatFormatting.AQUA));
        return Command.SINGLE_SUCCESS;
    }

    private static int holoStatus(FabricClientCommandSource source) {
        HologramSettings h = AedixClientMod.service().hologram();
        HologramSnapshot snap = HologramRenderer.currentSnapshot();
        String sliceDesc = h.sliceMode() == HologramSettings.SliceMode.ALL
                ? "ALL"
                : h.sliceMode() + "(" + h.sliceY() + ")";
        String msg = String.format(
                "[Aedix Holo] enabled=%s | alpha=%.2f | slice=%s | diff=%s | pendingPreview=%s | visibleVoxels=%d (staged=%d)",
                h.enabled(), h.alpha(), sliceDesc, h.diffOverlay(), h.showPendingPreviews(),
                snap.voxels().size(), snap.stagedPreviewCount()
        );
        source.sendFeedback(Component.literal(msg).withStyle(ChatFormatting.AQUA));
        return Command.SINGLE_SUCCESS;
    }

    private static int exportSchematic(FabricClientCommandSource source, String name) {
        try {
            var res = AedixClientMod.service().exportLitematic(name, "Aedix", "Exported from Aedix", true);
            String msg = "[Aedix Export] Saved " + res.get("file_name")
                    + " (" + res.get("total_blocks") + " blocks, " + res.get("size_bytes") + " bytes) -> "
                    + res.get("path");
            source.sendFeedback(Component.literal(msg).withStyle(ChatFormatting.GREEN));
            return Command.SINGLE_SUCCESS;
        } catch (AedixException ex) {
            source.sendError(Component.literal("[Aedix Export] " + ex.getMessage()));
            return 0;
        }
    }

    private static int importSchematic(FabricClientCommandSource source, String name) {
        try {
            var res = AedixClientMod.service().importLitematic(name, "imported", null, true, null, null, true);
            String msg = "[Aedix Import] Loaded " + res.get("file_name")
                    + " (" + res.get("total_blocks") + " blocks, dims=" + res.get("dimensions")
                    + ", origin=" + res.get("origin") + ")";
            source.sendFeedback(Component.literal(msg).withStyle(ChatFormatting.GREEN));
            return Command.SINGLE_SUCCESS;
        } catch (AedixException ex) {
            source.sendError(Component.literal("[Aedix Import] " + ex.getMessage()));
            return 0;
        }
    }

    private static int importWorldSelection(FabricClientCommandSource source) {
        try {
            var service = AedixClientMod.service();
            var regionOpt = service.selection().snapshot().region();
            if (regionOpt.isEmpty()) {
                source.sendError(Component.literal("[Aedix Import] Set pos1 and pos2 first (or use MCP import_world_region with min/max)."));
                return 0;
            }
            var res = service.importWorldRegion(
                    regionOpt.get(),
                    "world_import",
                    true,
                    Set.of(),
                    Set.of(),
                    false,
                    true,
                    null,
                    null,
                    true
            );
            String msg = "[Aedix Import] Imported " + res.get("imported_blocks")
                    + " world blocks (" + res.get("palette_size") + " states) into layer 'world_import'.";
            source.sendFeedback(Component.literal(msg).withStyle(ChatFormatting.GREEN));
            return Command.SINGLE_SUCCESS;
        } catch (AedixException ex) {
            source.sendError(Component.literal("[Aedix Import] " + ex.getMessage()));
            return 0;
        }
    }

    private static int rotateScene(FabricClientCommandSource source, int degrees) {
        try {
            var res = AedixClientMod.service().transformScene(null, null, degrees, "none", null, null);
            String msg = "[Aedix Rotate] Rotated scene by " + res.get("rotate_y")
                    + " deg (" + res.get("total_blocks") + " blocks, rev=" + res.get("scene_revision") + ").";
            source.sendFeedback(Component.literal(msg).withStyle(ChatFormatting.GREEN));
            return Command.SINGLE_SUCCESS;
        } catch (AedixException ex) {
            source.sendError(Component.literal("[Aedix Rotate] " + ex.getMessage()));
            return 0;
        }
    }

    private static int mirrorScene(FabricClientCommandSource source, String axis) {
        try {
            var res = AedixClientMod.service().transformScene(null, null, 0, axis, null, null);
            String msg = "[Aedix Mirror] Mirrored scene across " + res.get("mirror")
                    + "-axis (" + res.get("total_blocks") + " blocks, rev=" + res.get("scene_revision") + ").";
            source.sendFeedback(Component.literal(msg).withStyle(ChatFormatting.GREEN));
            return Command.SINGLE_SUCCESS;
        } catch (AedixException ex) {
            source.sendError(Component.literal("[Aedix Mirror] " + ex.getMessage()));
            return 0;
        }
    }

    @SuppressWarnings("unchecked")
    private static int showMaterialBill(FabricClientCommandSource source) {
        var blocks = AedixClientMod.service().scene().mergedBlocks();
        if (blocks.isEmpty()) {
            source.sendFeedback(Component.literal("[Aedix Bill] Scene is empty.").withStyle(ChatFormatting.GRAY));
            return Command.SINGLE_SUCCESS;
        }
        Map<String, Object> bill = PaletteService.materialBill(blocks, "scene");
        Object totalBlocks = bill.get("total_blocks");
        Object uniqueItems = bill.get("unique_items");
        Object totalStacks = bill.get("total_stacks");
        Object shulkers = bill.get("shulker_boxes_needed");
        source.sendFeedback(Component.literal("[Aedix Bill] blocks=" + totalBlocks
                + " | items=" + uniqueItems
                + " | stacks=" + totalStacks
                + " | shulkers=" + shulkers).withStyle(ChatFormatting.AQUA));

        Object rawItems = bill.get("items");
        if (rawItems instanceof List<?> items) {
            String top = items.stream()
                    .limit(6)
                    .filter(Map.class::isInstance)
                    .map(m -> {
                        Map<String, Object> item = (Map<String, Object>) m;
                        return shortBlockName(String.valueOf(item.get("item"))) + ":" + item.get("count");
                    })
                    .collect(Collectors.joining(", "));
            if (!top.isEmpty()) {
                source.sendFeedback(Component.literal("[Aedix Bill] Top: " + top).withStyle(ChatFormatting.GRAY));
            }
        }
        return Command.SINGLE_SUCCESS;
    }

    private static int applyBuild(FabricClientCommandSource source, Integer rate) {
        try {
            var res = AedixClientMod.service().applyToWorld(null, rate);
            String msg = "[Aedix Build] Job " + res.get("job_id")
                    + " | queued=" + res.get("queued_blocks")
                    + " (skipped=" + res.get("skipped_matching") + ")"
                    + " | rate=" + res.get("blocks_per_tick") + "/tick"
                    + " | rollback=" + res.get("snapshot_id");
            source.sendFeedback(Component.literal(msg).withStyle(ChatFormatting.GREEN));
            return Command.SINGLE_SUCCESS;
        } catch (AedixException ex) {
            source.sendError(Component.literal("[Aedix Build] " + ex.getMessage()));
            return 0;
        }
    }

    private static int buildStatus(FabricClientCommandSource source) {
        BuildJobStatus s = AedixClientMod.service().worldBuildStatus();
        String msg = "[Aedix Build] job=" + (s.jobId().isEmpty() ? "none" : s.jobId())
                + " | state=" + s.state()
                + " | progress=" + s.completedBlocks() + "/" + s.totalBlocks()
                + " | failed=" + s.failedBlocks()
                + " | rollbacks=" + AedixClientMod.service().rollbacks().size();
        source.sendFeedback(Component.literal(msg).withStyle(ChatFormatting.AQUA));
        return Command.SINGLE_SUCCESS;
    }

    private static int buildCancel(FabricClientCommandSource source) {
        BuildJobStatus s = AedixClientMod.service().cancelWorldBuild();
        source.sendFeedback(Component.literal("[Aedix Build] " + s.message()).withStyle(ChatFormatting.YELLOW));
        return Command.SINGLE_SUCCESS;
    }

    private static int buildSpeedStatus(FabricClientCommandSource source) {
        var wb = AedixClientMod.service().worldBuilder();
        if (wb == null) {
            source.sendError(Component.literal("[Aedix Build] WorldBuilder unavailable."));
            return 0;
        }
        source.sendFeedback(Component.literal("[Aedix Build] Speed = " + wb.commandsPerTick()
                + " cmds / " + wb.tickInterval() + " tick (use /aedix build speed <1..64> [tickInterval 1..20]).")
                .withStyle(ChatFormatting.AQUA));
        return Command.SINGLE_SUCCESS;
    }

    private static int buildSetSpeed(FabricClientCommandSource source, int commandsPerTick, int tickInterval) {
        var wb = AedixClientMod.service().worldBuilder();
        if (wb == null) {
            source.sendError(Component.literal("[Aedix Build] WorldBuilder unavailable."));
            return 0;
        }
        wb.setSpeed(commandsPerTick, tickInterval);
        source.sendFeedback(Component.literal("[Aedix Build] Speed updated to " + wb.commandsPerTick()
                + " cmds / " + wb.tickInterval() + " tick (applies immediately).")
                .withStyle(ChatFormatting.GREEN));
        return Command.SINGLE_SUCCESS;
    }

    private static int rollbackBuild(FabricClientCommandSource source, String snapshotId) {
        try {
            var res = AedixClientMod.service().rollbackWorldBuild(snapshotId, null);
            String msg = "[Aedix Rollback] Restoring " + res.get("restored_blocks")
                    + " blocks from " + res.get("snapshot_id")
                    + " (job=" + res.get("job_id") + ")";
            source.sendFeedback(Component.literal(msg).withStyle(ChatFormatting.GOLD));
            return Command.SINGLE_SUCCESS;
        } catch (AedixException ex) {
            source.sendError(Component.literal("[Aedix Rollback] " + ex.getMessage()));
            return 0;
        }
    }

    private static int fillSelectionBox(FabricClientCommandSource source, String block) {
        var regionOpt = AedixClientMod.service().selection().snapshot().region();
        if (regionOpt.isEmpty()) {
            source.sendError(Component.literal("[Aedix FillBox] Set pos1 and pos2 first, or pass 6 coordinates."));
            return 0;
        }
        return executeFillBox(source, regionOpt.get(), block);
    }

    private static int fillCoordsBox(
            FabricClientCommandSource source,
            int x1, int y1, int z1,
            int x2, int y2, int z2,
            String block
    ) {
        RegionBox box = RegionBox.fromCorners(new BlockCoord(x1, y1, z1), new BlockCoord(x2, y2, z2));
        return executeFillBox(source, box, block);
    }

    private static int executeFillBox(FabricClientCommandSource source, RegionBox box, String block) {
        try {
            var res = AedixClientMod.service().fillWorldBox(box, block, null, null, false);
            String msg = "[Aedix FillBox] Job " + res.get("job_id")
                    + " | block=" + res.get("block")
                    + " | blocks=" + res.get("total_blocks")
                    + " (" + res.get("total_commands") + " cmds, " + res.get("order") + ")"
                    + " | rate=" + res.get("blocks_per_tick") + " cmd/" + res.get("tick_interval") + "t";
            source.sendFeedback(Component.literal(msg).withStyle(ChatFormatting.GREEN));
            return Command.SINGLE_SUCCESS;
        } catch (AedixException ex) {
            source.sendError(Component.literal("[Aedix FillBox] " + ex.getMessage()));
            return 0;
        }
    }

    private static String shortBlockName(String id) {
        return id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
    }

    private static String formatCoord(BlockCoord c) {
        return "(" + c.x() + ", " + c.y() + ", " + c.z() + ")";
    }

    private static String formatBox(RegionBox b) {
        return formatCoord(b.min()) + "->" + formatCoord(b.max())
                + " [" + b.sizeX() + "x" + b.sizeY() + "x" + b.sizeZ() + "]";
    }
}
