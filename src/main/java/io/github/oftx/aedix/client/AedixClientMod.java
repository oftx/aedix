package io.github.oftx.aedix.client;

import io.github.oftx.aedix.client.command.AedixClientCommands;
import io.github.oftx.aedix.client.preview.VanillaBlockTextureProvider;
import io.github.oftx.aedix.client.render.HologramRenderer;
import io.github.oftx.aedix.client.render.SelectionGizmoRenderer;
import io.github.oftx.aedix.client.world.ClientCommandBuilder;
import io.github.oftx.aedix.client.world.ClientWorldReader;
import io.github.oftx.aedix.core.AedixService;
import io.github.oftx.aedix.core.config.AedixConfig;
import io.github.oftx.aedix.core.config.AedixConfigStore;
import io.github.oftx.aedix.core.preview.OffscreenPreviewRenderer;
import io.github.oftx.aedix.mcp.EmbeddedMcpServer;
import io.github.oftx.aedix.mcp.McpServerHost;
import io.github.oftx.aedix.world.WorldBuilder;
import io.github.oftx.aedix.world.WorldReader;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.SharedConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;

public final class AedixClientMod implements ClientModInitializer {

    public static final String MOD_ID = "aedix";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static AedixService service;
    private static WorldReader worldReader;
    private static ClientCommandBuilder worldBuilder;
    private static McpServerHost mcpServer;
    private static VanillaBlockTextureProvider textureProvider;

    @Override
    public void onInitializeClient() {
        Path configPath = FabricLoader.getInstance().getConfigDir().resolve("aedix.json");
        Path schematicsDir = FabricLoader.getInstance().getGameDir().resolve("schematics");
        AedixConfigStore store = new AedixConfigStore(configPath);
        AedixConfig config;
        try {
            config = store.loadOrCreate();
        } catch (IOException ex) {
            LOGGER.error("Failed to load Aedix config from {}, falling back to defaults", configPath, ex);
            config = AedixConfig.defaults();
        }

        worldReader = new ClientWorldReader();
        worldBuilder = new ClientCommandBuilder(worldReader);
        worldBuilder.registerTickHandler();

        textureProvider = new VanillaBlockTextureProvider();
        OffscreenPreviewRenderer.setTextureProvider(textureProvider);

        service = new AedixService(
                config,
                worldReader,
                worldBuilder,
                new ClientMainThreadDispatcher(),
                schematicsDir,
                () -> SharedConstants.getCurrentVersion().dataVersion().version()
        );
        mcpServer = new EmbeddedMcpServer(service);

        AedixClientCommands.register();
        SelectionGizmoRenderer.register();
        HologramRenderer.register();

        if (config.mcpAutoStart()) {
            try {
                mcpServer.start();
                LOGGER.info("Aedix MCP server listening at {}", mcpServer.endpointUrl());
            } catch (RuntimeException ex) {
                LOGGER.error("Failed to auto-start Aedix MCP server", ex);
            }
        }

        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            if (worldBuilder != null) {
                worldBuilder.cancelBuild();
            }
            HologramRenderer.clearCaches();
            if (textureProvider != null) {
                textureProvider.clearCache();
            }
            if (mcpServer != null && mcpServer.isRunning()) {
                mcpServer.stop();
                LOGGER.info("Aedix MCP server stopped.");
            }
        });

        LOGGER.info("Aedix initialized (MCP autoStart={}, endpoint={}, schematics={})",
                config.mcpAutoStart(), mcpServer.endpointUrl(), schematicsDir);
    }

    public static AedixService service() {
        return service;
    }

    public static WorldReader worldReader() {
        return worldReader;
    }

    public static WorldBuilder worldBuilder() {
        return worldBuilder;
    }

    public static McpServerHost mcpServer() {
        return mcpServer;
    }
}
