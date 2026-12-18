package io.github.oftx.aedix.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixException.ErrorCode;
import io.github.oftx.aedix.core.AedixService;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.core.preview.OffscreenPreviewRenderer;
import io.github.oftx.aedix.core.preview.PreviewCamera;
import io.github.oftx.aedix.core.preview.PreviewCamera.RenderMode;
import io.github.oftx.aedix.core.scene.SceneSummary;
import io.github.oftx.aedix.core.selection.SelectionState;
import io.github.oftx.aedix.core.terrain.TerrainSnapshot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Pure-Java registry of Aedix MCP tools and resources backed by {@link AedixService}.
 * Uses a hybrid progressive-disclosure surface: 7 focused top-level tools
 * ({@code get_session_status}, {@code capture_preview}, {@code apply_to_world},
 * {@code fill_world_box}, {@code rollback_world_build}, {@code domain_describe}, {@code domain_call})
 * plus 7 on-demand domains ({@code world}, {@code scene}, {@code io}, {@code script},
 * {@code geometry}, {@code palette}, {@code lint}).
 */
public final class McpToolRegistry {

    private final AedixService service;
    private final DomainDispatcher domainDispatcher;

    public McpToolRegistry(AedixService service) {
        this.service = Objects.requireNonNull(service, "service");
        this.domainDispatcher = new DomainDispatcher(this.service);
    }

    public List<Map<String, Object>> listTools() {
        List<Map<String, Object>> tools = new ArrayList<>();
        tools.add(toolDef(
                "get_session_status",
                "Read current Minecraft world status, player position/facing/crosshair target, scene origin, unconstrained mode flag, optional selection/write-lock, scene revision, layers, and undo/redo depths.",
                schemaObj(Map.of(), List.of())
        ));
        Map<String, Object> capProps = new LinkedHashMap<>();
        capProps.put("view", prop("string", "Preset camera angle: iso_ne (default), iso_nw, iso_se, iso_sw, front, back, left, right, top, eye"));
        capProps.put("views", propArray("string", "Optional list of 2..4 preset angles to render a labeled multi-angle contact sheet PNG"));
        capProps.put("mode", prop("string", "Render mode: textured (default), clay, diff, or slope (terrain slope/cliff heatmap with highlighted build)"));
        capProps.put("yaw", prop("number", "Optional custom camera yaw degrees"));
        capProps.put("pitch", prop("number", "Optional custom camera pitch degrees (-85..89)"));
        capProps.put("zoom", prop("number", "Optional zoom multiplier (0.25..6.0, default 1.0)"));
        capProps.put("focus", propArray("integer", "Optional [x,y,z] selection-local focus coordinate for close-up inspection"));
        capProps.put("slice_y", prop("integer", "Optional max selection-local Y slice cutoff"));
        capProps.put("include_terrain", prop("boolean", "Include desaturated real terrain context (default true)"));
        capProps.put("include_pending_preview", prop("boolean", "Include staged uncommitted previews (default true)"));
        capProps.put("width", prop("integer", "Image width in pixels (160..1024, default 640)"));
        capProps.put("height", prop("integer", "Image height in pixels (120..768, default 480)"));
        capProps.put("save_name", prop("string", "Optional filename to also save PNG under schematics/previews/"));
        tools.add(toolDef(
                "capture_preview",
                "Render an offscreen 3D PNG preview (single angle or multi-angle contact sheet) of the current VoxelScene and return it as a Base64 image content block for multimodal visual review.",
                schemaObj(capProps, List.of())
        ));
        Map<String, Object> applyProps = new LinkedHashMap<>();
        applyProps.put("expected_revision", prop("integer", "Optional expected scene revision guard"));
        applyProps.put("blocks_per_tick", prop("integer", "Rate limit in blocks per client tick (1..64, default 8)"));
        applyProps.put("auto_connect", prop("boolean", "If true, auto-complete omitted connection states (stairs/fences/walls/panes/doors/double chests) right before queuing placement (default false)"));
        applyProps.put("include_world_neighbors", prop("boolean", "When auto_connect=true, also sample adjacent live-world blocks for local renovation connections (default false)"));
        applyProps.put("update_world_neighbors", prop("boolean", "When auto_connect=true and include_world_neighbors=true, also update affected adjacent live-world connectable blocks for bidirectional joins (default true)"));
        tools.add(toolDef(
                "apply_to_world",
                "Apply committed VoxelScene blocks into the live Minecraft world bottom-up using rate-limited placement. Automatically records a pre-build rollback snapshot.",
                schemaObj(applyProps, List.of())
        ));
        Map<String, Object> fillBoxProps = new LinkedHashMap<>();
        fillBoxProps.put("min", propArray("integer", "World [x, y, z] first corner (paired with max; omit both to use active selection)"));
        fillBoxProps.put("max", propArray("integer", "World [x, y, z] opposite corner (paired with min; coordinates are auto-normalized)"));
        fillBoxProps.put("block", prop("string", "Target block state to fill (default 'minecraft:air'; namespace optional)"));
        fillBoxProps.put("max_fill_volume", prop("integer", "Max blocks per /fill command (1..32768, default 32768)"));
        fillBoxProps.put("commands_per_tick", prop("integer", "Optional dispatch rate in commands per tick (1..64; omit for client/multiplayer-safe default)"));
        fillBoxProps.put("dry_run", prop("boolean", "Preview split command count and unloaded chunks without modifying the world (default false)"));
        tools.add(toolDef(
                "fill_world_box",
                "Directly partition any large world bounding box into chunked /fill commands (up to 32,768 blocks each) with zero world diffing and no rollback snapshot. Ideal for ultra-fast bulk air clearing or solid fills exceeding vanilla /fill limits.",
                schemaObj(fillBoxProps, List.of())
        ));
        tools.add(toolDef(
                "rollback_world_build",
                "Restore the live Minecraft world to its pre-build state from the latest or specified rollback snapshot.",
                schemaObj(Map.of(
                        "snapshot_id", prop("string", "Optional snapshot ID returned by apply_to_world (defaults to latest)"),
                        "blocks_per_tick", prop("integer", "Rate limit in blocks per client tick (1..64, default 8)")
                ), List.of())
        ));
        tools.add(toolDef(
                "domain_describe",
                "Discover and inspect progressive capability domains (world, scene, io, script, geometry, palette, lint) and their action schemas, or search actions by keyword.",
                schemaObj(Map.of(
                        "domain", prop("string", "Optional domain name (world, scene, io, script, geometry, palette, lint). Omit to list all domains."),
                        "query", prop("string", "Optional keyword search across all domains, actions, descriptions, and parameters (e.g. 'terrain', 'litematic', 'undo', 'stairs').")
                ), List.of())
        ));
        Map<String, Object> domainCallProps = new LinkedHashMap<>();
        domainCallProps.put("domain", prop("string", "Target domain name (world, scene, io, script, geometry, palette, lint)"));
        domainCallProps.put("action", prop("string", "Action name within the domain"));
        domainCallProps.put("arguments", Map.of(
                "type", "object",
                "additionalProperties", true,
                "description", "Action-specific JSON arguments object (or use arguments_json if your client strips free-form objects)"
        ));
        domainCallProps.put("arguments_json", prop("string", "Optional JSON-encoded object string of action-specific arguments (strict-schema-safe alternative to arguments)"));
        tools.add(toolDef(
                "domain_call",
                "Invoke an action inside a progressive capability domain (world, scene, io, script, geometry, palette, lint). Call domain_describe first to inspect schemas. Pass parameters via arguments or arguments_json.",
                schemaObj(domainCallProps, List.of("domain", "action"))
        ));
        return tools;
    }

    public List<Map<String, Object>> listResources() {
        return List.of(
                resourceDef("aedix://session/status", "Session Status", "Current Minecraft world, selection, write-lock, and scene revision."),
                resourceDef("aedix://site/terrain", "Site Terrain", "Vegetation-filtered terrain elevation and surface materials for the active selection."),
                resourceDef("aedix://scene/summary", "Scene Summary", "Committed layers, block counts, palette, and pending previews.")
        );
    }

    public Map<String, Object> readResource(String uri) {
        return switch (uri) {
            case "aedix://session/status" -> buildSessionStatus();
            case "aedix://site/terrain" -> domainDispatcher.handleSiteTerrain(new JsonObject());
            case "aedix://scene/summary" -> domainDispatcher.handleSceneSummary();
            default -> throw new AedixException(ErrorCode.INVALID_ARGUMENT, "Unknown resource URI: " + uri);
        };
    }

    public Map<String, Object> callTool(String name, JsonObject args) {
        JsonObject safeArgs = args == null ? new JsonObject() : args;
        return switch (name) {
            case "get_session_status" -> buildSessionStatus();
            case "capture_preview" -> handleCapturePreview(safeArgs);
            case "apply_to_world" -> {
                boolean includeWorld = optBool(safeArgs, "include_world_neighbors", false);
                yield service.applyToWorld(
                        optLong(safeArgs, "expected_revision"),
                        optIntegerObj(safeArgs, "blocks_per_tick"),
                        optBool(safeArgs, "auto_connect", false),
                        includeWorld,
                        optBool(safeArgs, "update_world_neighbors", includeWorld)
                );
            }
            case "fill_world_box" -> handleFillWorldBox(safeArgs);
            case "rollback_world_build" -> service.rollbackWorldBuild(
                    optString(safeArgs, "snapshot_id", null),
                    optIntegerObj(safeArgs, "blocks_per_tick")
            );
            case "domain_describe" -> domainDispatcher.describe(
                    optString(safeArgs, "domain", null),
                    optString(safeArgs, "query", null)
            );
            case "domain_call" -> domainDispatcher.call(
                    reqString(safeArgs, "domain"),
                    reqString(safeArgs, "action"),
                    resolveDomainCallArguments(safeArgs)
            );
            default -> throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                    "Unknown tool: " + name
                            + ". Available top-level tools: get_session_status, capture_preview, apply_to_world, fill_world_box, rollback_world_build, domain_describe, domain_call."
                            + " Use domain_describe(query='" + name + "') to locate domain actions.");
        };
    }

    private Map<String, Object> buildSessionStatus() {
        SelectionState sel = service.selection().snapshot();
        SceneSummary scene = service.scene().summary();
        AedixService.PlayerContext player = service.readPlayerContext();
        boolean inWorld = player.inWorld();

        Map<String, Object> playerMap = new LinkedHashMap<>();
        playerMap.put("in_world", inWorld);
        playerMap.put("position", player.position().map(c -> List.of(c.x(), c.y(), c.z())).orElse(null));
        playerMap.put("facing", player.facing());
        playerMap.put("target_block", player.targetBlock().map(c -> List.of(c.x(), c.y(), c.z())).orElse(null));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("in_world", inWorld);
        out.put("dimension", player.dimension());
        out.put("unconstrained_mode", sel.region().isEmpty());
        out.put("scene_origin", service.currentSceneOrigin().map(c -> List.of(c.x(), c.y(), c.z())).orElse(null));
        out.put("player", playerMap);
        out.put("selection_revision", sel.revision());
        out.put("selection", sel.region().map(McpToolRegistry::regionToMap).orElse(null));
        out.put("write_lock", sel.writeLock().map(McpToolRegistry::regionToMap).orElse(null));
        out.put("scene_revision", scene.revision());
        out.put("layers", scene.layerIds());
        out.put("total_voxels", scene.totalVoxels());
        out.put("undo_depth", scene.undoDepth());
        out.put("redo_depth", scene.redoDepth());
        out.put("pending_previews", scene.pendingPreviewIds());
        var job = service.worldBuildStatus();
        Map<String, Object> jobMap = new LinkedHashMap<>();
        jobMap.put("job_id", job.jobId());
        jobMap.put("state", job.state().name());
        jobMap.put("total_blocks", job.totalBlocks());
        jobMap.put("completed_blocks", job.completedBlocks());
        jobMap.put("failed_blocks", job.failedBlocks());
        jobMap.put("message", job.message());
        out.put("build_job", jobMap);
        out.put("rollback_snapshots", service.rollbacks().size());
        return out;
    }

    private Map<String, Object> handleFillWorldBox(JsonObject args) {
        BlockCoord min = optCoord(args, "min");
        BlockCoord max = optCoord(args, "max");
        if (min == null && max == null) {
            min = optCoord(args, "from");
            max = optCoord(args, "to");
        }
        RegionBox region;
        if (min != null || max != null) {
            if (min == null || max == null) {
                throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                        "Both min and max [x, y, z] corners must be provided together");
            }
            region = RegionBox.fromCorners(min, max);
        } else {
            region = service.selection().snapshot().region()
                    .orElseThrow(() -> new AedixException(ErrorCode.NO_SELECTION,
                            "Provide min and max [x, y, z] corners, or set an active pos1/pos2 selection"));
        }

        String block = optString(args, "block", "minecraft:air");
        Integer maxFillVolume = optIntegerObj(args, "max_fill_volume");
        Integer commandsPerTick = optIntegerObj(args, "commands_per_tick");
        if (commandsPerTick == null) {
            commandsPerTick = optIntegerObj(args, "blocks_per_tick");
        }
        boolean dryRun = optBool(args, "dry_run", false);
        return service.fillWorldBox(region, block, maxFillVolume, commandsPerTick, dryRun);
    }

    private Map<String, Object> handleCapturePreview(JsonObject args) {
        SelectionState sel = service.selection().snapshot();
        RegionBox region = sel.region().orElse(null);
        BlockCoord origin = service.effectiveOrigin();

        boolean includeTerrain = optBool(args, "include_terrain", true);
        boolean includePending = optBool(args, "include_pending_preview", true);
        RenderMode mode = RenderMode.parse(optString(args, "mode", "textured"));
        Integer sliceY = optIntegerObj(args, "slice_y");
        int width = optInt(args, "width", PreviewCamera.DEFAULT_WIDTH);
        int height = optInt(args, "height", PreviewCamera.DEFAULT_HEIGHT);
        String saveName = optString(args, "save_name", null);

        TerrainSnapshot terrain = null;
        if (includeTerrain && service.worldReader() != null && service.isWorldLoaded()) {
            try {
                terrain = service.sampleTerrainAroundScene(4);
            } catch (AedixException ignored) {
                terrain = null;
            }
        }

        List<String> multiViews = optStringList(args, "views");
        OffscreenPreviewRenderer.RenderOutput renderOut;
        String viewDesc;

        if (!multiViews.isEmpty()) {
            renderOut = OffscreenPreviewRenderer.renderContactSheet(
                    service.scene(),
                    region,
                    origin,
                    terrain,
                    service.worldReader(),
                    multiViews,
                    mode,
                    includeTerrain,
                    includePending,
                    sliceY,
                    width,
                    height
            );
            viewDesc = "contact_sheet:" + String.join(",", multiViews);
        } else {
            String view = optString(args, "view", "iso_ne");
            Double yaw = optDoubleObj(args, "yaw");
            Double pitch = optDoubleObj(args, "pitch");
            Double zoom = optDoubleObj(args, "zoom");
            BlockCoord focus = optCoord(args, "focus");

            PreviewCamera cam = PreviewCamera.fromPreset(
                    view, yaw, pitch, zoom, focus,
                    mode, includeTerrain, includePending, sliceY, width, height
            );
            renderOut = OffscreenPreviewRenderer.render(
                    service.scene(),
                    region,
                    origin,
                    terrain,
                    service.worldReader(),
                    cam,
                    true
            );
            viewDesc = cam.viewLabel();
        }

        String savedPath = null;
        if (saveName != null && !saveName.isBlank()) {
            String clean = saveName.trim().replaceAll("[^a-zA-Z0-9._-]", "_");
            if (!clean.endsWith(".png")) {
                clean = clean + ".png";
            }
            Path previewDir = service.schematicsDir().resolve("previews");
            Path target = previewDir.resolve(clean);
            try {
                Files.createDirectories(previewDir);
                Files.write(target, renderOut.pngBytes());
                savedPath = target.toAbsolutePath().toString();
            } catch (IOException ex) {
                throw new AedixException(ErrorCode.INTERNAL_ERROR, "Failed to save preview PNG: " + ex.getMessage());
            }
        }

        String base64Png = Base64.getEncoder().encodeToString(renderOut.pngBytes());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("view", viewDesc);
        out.put("mode", mode.name().toLowerCase(Locale.ROOT));
        out.put("width", renderOut.width());
        out.put("height", renderOut.height());
        out.put("rendered_voxels", renderOut.renderedVoxels());
        out.put("terrain_voxels", renderOut.terrainVoxels());
        out.put("png_bytes", renderOut.pngBytes().length);
        out.put("scene_revision", service.scene().revision());
        if (savedPath != null) {
            out.put("saved_path", savedPath);
        }
        out.put("_mcp_images", List.of(Map.of(
                "mimeType", "image/png",
                "data", base64Png
        )));
        return out;
    }

    private static Double optDoubleObj(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return null;
        }
        try {
            return el.getAsDouble();
        } catch (Exception ex) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, key + " must be a number");
        }
    }

    private static BlockCoord optCoord(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return null;
        }
        return reqCoord(obj, key);
    }

    private static List<String> optStringList(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return List.of();
        }
        if (!el.isJsonArray()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, key + " must be an array of strings");
        }
        List<String> out = new ArrayList<>();
        for (JsonElement item : el.getAsJsonArray()) {
            if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString() && !item.getAsString().isBlank()) {
                out.add(item.getAsString().trim());
            }
        }
        return out;
    }

    private static BlockCoord reqCoord(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonArray() || el.getAsJsonArray().size() != 3) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, key + " must be a 3-element [x, y, z] integer array");
        }
        JsonArray a = el.getAsJsonArray();
        try {
            return new BlockCoord(a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt());
        } catch (Exception ex) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, key + " must contain integers");
        }
    }

    private static String reqString(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString() || el.getAsString().isBlank()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, key + " must be a non-empty string");
        }
        return el.getAsString();
    }

    private static Long optLong(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return null;
        }
        try {
            return el.getAsLong();
        } catch (Exception ex) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, key + " must be an integer");
        }
    }

    private static int optInt(JsonObject obj, String key, int fallback) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return fallback;
        }
        try {
            return el.getAsInt();
        } catch (Exception ex) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, key + " must be an integer");
        }
    }

    private static Integer optIntegerObj(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return null;
        }
        try {
            return el.getAsInt();
        } catch (Exception ex) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, key + " must be an integer");
        }
    }

    private static String optString(JsonObject obj, String key, String fallback) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return fallback;
        }
        return el.getAsString();
    }

    private static boolean optBool(JsonObject obj, String key, boolean fallback) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return fallback;
        }
        return el.getAsBoolean();
    }

    private static JsonObject resolveDomainCallArguments(JsonObject safeArgs) {
        JsonObject fromObj = parseObjectOrJsonString(safeArgs.get("arguments"), "arguments");
        JsonElement jsonEl = safeArgs.get("arguments_json");
        if (jsonEl == null || jsonEl.isJsonNull()) {
            return fromObj;
        }
        JsonObject fromJsonStr = parseObjectOrJsonString(jsonEl, "arguments_json");
        if (fromObj.isEmpty()) {
            return fromJsonStr;
        }
        JsonObject merged = fromObj.deepCopy();
        for (Map.Entry<String, JsonElement> e : fromJsonStr.entrySet()) {
            merged.add(e.getKey(), e.getValue());
        }
        return merged;
    }

    private static JsonObject parseObjectOrJsonString(JsonElement el, String key) {
        if (el == null || el.isJsonNull()) {
            return new JsonObject();
        }
        if (el.isJsonObject()) {
            return el.getAsJsonObject();
        }
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            String raw = el.getAsString().trim();
            if (raw.isEmpty()) {
                return new JsonObject();
            }
            try {
                JsonElement parsed = JsonParser.parseString(raw);
                if (!parsed.isJsonObject()) {
                    throw new AedixException(ErrorCode.INVALID_ARGUMENT, key + " must decode to a JSON object");
                }
                return parsed.getAsJsonObject();
            } catch (AedixException ex) {
                throw ex;
            } catch (Exception ex) {
                throw new AedixException(ErrorCode.INVALID_ARGUMENT, key + " is not valid JSON: " + ex.getMessage());
            }
        }
        throw new AedixException(ErrorCode.INVALID_ARGUMENT, key + " must be a JSON object or JSON object string");
    }

    private static Map<String, Object> regionToMap(RegionBox r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("min", List.of(r.min().x(), r.min().y(), r.min().z()));
        m.put("max", List.of(r.max().x(), r.max().y(), r.max().z()));
        m.put("size", List.of(r.sizeX(), r.sizeY(), r.sizeZ()));
        m.put("volume", r.volume());
        return m;
    }

    private static Map<String, Object> toolDef(String name, String description, Map<String, Object> inputSchema) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("description", description);
        m.put("inputSchema", inputSchema);
        return m;
    }

    private static Map<String, Object> resourceDef(String uri, String name, String description) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("uri", uri);
        m.put("name", name);
        m.put("description", description);
        m.put("mimeType", "application/json");
        return m;
    }

    private static Map<String, Object> schemaObj(Map<String, Object> properties, List<String> required) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "object");
        m.put("properties", properties);
        if (!required.isEmpty()) {
            m.put("required", required);
        }
        return m;
    }

    private static Map<String, Object> prop(String type, String description) {
        return Map.of("type", type, "description", description);
    }

    private static Map<String, Object> propArray(String itemType, String description) {
        return Map.of(
                "type", "array",
                "items", Map.of("type", itemType),
                "description", description
        );
    }
}
