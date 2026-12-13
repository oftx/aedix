package io.github.oftx.aedix.core.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AedixConfigStoreTest {

    @TempDir
    Path tempDir;

    @Test
    void createsDefaultConfigWhenMissing() throws Exception {
        Path configFile = tempDir.resolve("aedix.json");
        AedixConfigStore store = new AedixConfigStore(configFile);

        AedixConfig loaded = store.loadOrCreate();

        assertTrue(Files.exists(configFile));
        assertEquals(AedixConfig.defaults(), loaded);
    }

    @Test
    void sanitizesInvalidValuesOnLoad() throws Exception {
        Path configFile = tempDir.resolve("aedix.json");
        Files.writeString(configFile, """
                {
                  "mcpAutoStart": false,
                  "mcpHost": "   ",
                  "mcpPort": 80,
                  "authToken": " secret-token ",
                  "maxSelectionVolume": -10,
                  "mainThreadTimeoutMs": 50,
                  "allowWorldCommandBuild": true,
                  "commandBlocksPerTick": 9999
                }
                """);

        AedixConfigStore store = new AedixConfigStore(configFile);
        AedixConfig loaded = store.loadOrCreate();

        assertEquals(AedixConfig.DEFAULT_MCP_HOST, loaded.mcpHost());
        assertEquals(AedixConfig.DEFAULT_MCP_PORT, loaded.mcpPort());
        assertEquals("secret-token", loaded.authToken());
        assertEquals(AedixConfig.DEFAULT_MAX_SELECTION_VOLUME, loaded.maxSelectionVolume());
        assertEquals(1_000, loaded.mainThreadTimeoutMs());
        assertEquals(200, loaded.commandBlocksPerTick());
    }
}
