package io.github.oftx.aedix.core.config;

/**
 * Runtime configuration for Aedix, stored as JSON in the Minecraft config directory.
 */
public record AedixConfig(
        boolean mcpAutoStart,
        String mcpHost,
        int mcpPort,
        boolean mcpRequireAuth,
        String authToken,
        int maxSelectionVolume,
        int mainThreadTimeoutMs,
        boolean allowWorldCommandBuild,
        int commandBlocksPerTick
) {
    public static final String DEFAULT_MCP_HOST = "127.0.0.1";
    public static final int DEFAULT_MCP_PORT = 25575;
    public static final int DEFAULT_MAX_SELECTION_VOLUME = 65_536;
    public static final int DEFAULT_MAIN_THREAD_TIMEOUT_MS = 10_000;
    public static final int DEFAULT_COMMAND_BLOCKS_PER_TICK = 10;

    public static AedixConfig defaults() {
        return new AedixConfig(
                true,
                DEFAULT_MCP_HOST,
                DEFAULT_MCP_PORT,
                false,
                "",
                DEFAULT_MAX_SELECTION_VOLUME,
                DEFAULT_MAIN_THREAD_TIMEOUT_MS,
                true,
                DEFAULT_COMMAND_BLOCKS_PER_TICK
        );
    }

    public AedixConfig withMcpRequireAuth(boolean requireAuth) {
        return new AedixConfig(
                mcpAutoStart,
                mcpHost,
                mcpPort,
                requireAuth,
                authToken,
                maxSelectionVolume,
                mainThreadTimeoutMs,
                allowWorldCommandBuild,
                commandBlocksPerTick
        );
    }

    public AedixConfig sanitized() {
        String host = (mcpHost == null || mcpHost.isBlank()) ? DEFAULT_MCP_HOST : mcpHost.trim();
        int port = (mcpPort >= 1024 && mcpPort <= 65535) ? mcpPort : DEFAULT_MCP_PORT;
        String token = authToken == null ? "" : authToken.trim();
        int maxVol = Math.clamp(maxSelectionVolume <= 0 ? DEFAULT_MAX_SELECTION_VOLUME : maxSelectionVolume, 64, 2_097_152);
        int timeoutMs = Math.clamp(mainThreadTimeoutMs <= 0 ? DEFAULT_MAIN_THREAD_TIMEOUT_MS : mainThreadTimeoutMs, 1_000, 120_000);
        int blocksPerTick = Math.clamp(commandBlocksPerTick <= 0 ? DEFAULT_COMMAND_BLOCKS_PER_TICK : commandBlocksPerTick, 1, 200);
        return new AedixConfig(
                mcpAutoStart,
                host,
                port,
                mcpRequireAuth,
                token,
                maxVol,
                timeoutMs,
                allowWorldCommandBuild,
                blocksPerTick
        );
    }
}
