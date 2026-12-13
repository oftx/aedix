package io.github.oftx.aedix.core.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Pure-Java JSON persistence for {@link AedixConfig}.
 */
public final class AedixConfigStore {

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();

    private final Path configPath;

    public AedixConfigStore(Path configPath) {
        this.configPath = Objects.requireNonNull(configPath, "configPath");
    }

    public Path configPath() {
        return configPath;
    }

    public AedixConfig loadOrCreate() throws IOException {
        if (Files.notExists(configPath)) {
            AedixConfig defaults = AedixConfig.defaults();
            save(defaults);
            return defaults;
        }
        String raw = Files.readString(configPath, StandardCharsets.UTF_8);
        AedixConfig parsed;
        try {
            parsed = GSON.fromJson(raw, AedixConfig.class);
        } catch (JsonParseException ex) {
            parsed = null;
        }
        AedixConfig clean = (parsed == null ? AedixConfig.defaults() : parsed).sanitized();
        if (!clean.equals(parsed)) {
            save(clean);
        }
        return clean;
    }

    public void save(AedixConfig config) throws IOException {
        Objects.requireNonNull(config, "config");
        Path parent = configPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(configPath, GSON.toJson(config.sanitized()) + System.lineSeparator(), StandardCharsets.UTF_8);
    }
}
