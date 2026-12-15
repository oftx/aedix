package io.github.oftx.aedix.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixException.ErrorCode;
import io.github.oftx.aedix.core.AedixService;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.core.preview.OffscreenPreviewRenderer;
import io.github.oftx.aedix.core.preview.PreviewCamera;
import io.github.oftx.aedix.core.preview.PreviewCamera.RenderMode;
import io.github.oftx.aedix.core.scene.OpReceipt;
import io.github.oftx.aedix.core.scene.SceneSummary;
import io.github.oftx.aedix.core.scene.VoxelOp;
import io.github.oftx.aedix.core.selection.SelectionState;
import io.github.oftx.aedix.core.terrain.TerrainSnapshot;
import io.github.oftx.aedix.core.terrain.WorldBlockScanner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pure-Java registry of Phase 2 MCP tools and resources backed by {@link AedixService}.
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
        tools.add(toolDef(
                "set_scene_origin",
                "Set or move the world anchor origin [x, y, z] for local voxel coordinates (0, 0, 0) without requiring a selection box.",
                schemaObj(Map.of(
                        "origin", propArray("Explicit world [x, y, z] anchor coordinate"),
                        "use_player_target", prop("boolean", "If true, anchor at the block under the player's crosshair (falls back to player feet)"),
                        "use_player_feet", prop("boolean", "If true, anchor at the player's current block position")
                ), List.of())
        ));
        Map<String, Object> terrainProps = new LinkedHashMap<>();
        terrainProps.put("center", propArray("Optional world [x, y, z] center to sample around when no selection is active"));
        terrainProps.put("anchor", prop("string", "Optional anchor when center is omitted: 'origin' (default), 'player', or 'crosshair'"));
        terrainProps.put("radius", prop("integer", "Optional XZ sampling radius around center/origin (1..48, default 16) when no selection is active"));
        terrainProps.put("min_x", prop("integer", "Inclusive local min X within the sampled region (default 0)"));
        terrainProps.put("max_x", prop("integer", "Inclusive local max X within the sampled region (default sizeX-1)"));
        terrainProps.put("min_z", prop("integer", "Inclusive local min Z within the sampled region (default 0)"));
        terrainProps.put("max_z", prop("integer", "Inclusive local max Z within the sampled region (default sizeZ-1)"));
        terrainProps.put("include_block_stats", prop("boolean", "Include surface material frequency counts (default true)"));
        terrainProps.put("include_site_analysis", prop("boolean", "Include semantic site analysis: recommended floor Y, flat patches, man-made structures, cliffs, overhangs, and ASCII map (default true)"));
        terrainProps.put("include_raw_grid", prop("boolean", "Include full 2D height_map and water_mask arrays (default true; set false for compact token-saving semantic summary)"));
        tools.add(toolDef(
                "get_site_terrain",
                "Sample terrain elevation (vegetation filtered), semantic site analysis (natural vs man-made, flat patches, cliffs, overhangs, ASCII map), water mask, and surface block counts around origin, player/crosshair, explicit center+radius, or active selection.",
                schemaObj(terrainProps, List.of())
        ));
        Map<String, Object> scanProps = new LinkedHashMap<>();
        scanProps.put("min", propArray("Optional inclusive world [x, y, z] min corner (must be paired with max)"));
        scanProps.put("max", propArray("Optional inclusive world [x, y, z] max corner (must be paired with min)"));
        scanProps.put("center", propArray("Optional world [x, y, z] center when min/max are omitted (defaults to scene origin)"));
        scanProps.put("radius_xz", prop("integer", "XZ half-extent around center when min/max are omitted (0..24, default 8)"));
        scanProps.put("radius_y", prop("integer", "Y half-extent around center when min/max are omitted (0..24, default 8)"));
        scanProps.put("include_air", prop("boolean", "Include air blocks in output (default false, sparse non-air)"));
        scanProps.put("include_states", prop("boolean", "Include full block state properties e.g. axis/facing (default false)"));
        scanProps.put("surface_only", prop("boolean", "Only return exposed surface blocks adjacent to air/water/transparent blocks, skipping buried underground solid fill (default false)"));
        scanProps.put("format", prop("string", "Output encoding: 'points' ([x,y,z,paletteIdx], default) or 'cuboids' (lossless merged [x1,y1,z1,x2,y2,z2,paletteIdx] boxes)"));
        scanProps.put("include_blocks", propArray("Optional whitelist of base block IDs to return (e.g. ['minecraft:oak_log'])"));
        scanProps.put("exclude_blocks", propArray("Optional blacklist of base block IDs to skip (e.g. ['minecraft:sand'])"));
        scanProps.put("max_blocks", prop("integer", "Maximum returned entries (points or cuboids, 1..32768, default 8192)"));
        tools.add(toolDef(
                "scan_world_blocks",
                "Read actual 3D blocks in the live Minecraft world within a bounding box (min/max or center+radius). Supports exposed surface_only filtering and lossless cuboids compression for inspecting hollow frames, interiors, overhangs, and existing builds with minimal tokens.",
                schemaObj(scanProps, List.of())
        ));
        Map<String, Object> previewOpsProps = new LinkedHashMap<>();
        previewOpsProps.put("op_id", prop("string", "Unique stable operation ID for idempotency"));
        previewOpsProps.put("expected_revision", prop("integer", "Expected current scene revision guard"));
        previewOpsProps.put("layer_id", prop("string", "Target named layer ID"));
        previewOpsProps.put("replace_layer", prop("boolean", "If true, clears writable blocks in layer before applying ops (default false)"));
        previewOpsProps.put("ops", propArray("Array of geometric operations in selection-local coordinates"));
        previewOpsProps.put("auto_connect", prop("boolean", "If true, automatically compute omitted stairs/fences/walls/panes/doors/double-chest connections before staging (default true)"));
        previewOpsProps.put("include_world_neighbors", prop("boolean", "When auto_connect=true, also sample adjacent live-world blocks for local renovation connections (default false)"));
        previewOpsProps.put("update_world_neighbors", prop("boolean", "When include_world_neighbors=true, also update affected adjacent live-world connectable blocks for bidirectional joins (default true)"));
        previewOpsProps.put("preserve_explicit_states", prop("boolean", "When auto_connect=true, preserve explicitly authored state properties like shape=straight or type=single (default true)"));
        tools.add(toolDef(
                "preview_voxel_ops",
                "Stage a batch of geometric operations (fill_box, hollow_box, set_block, clear_box) on a named layer without mutating committed scene state. Respects write-lock and revision guards.",
                schemaObj(previewOpsProps, List.of("op_id", "layer_id", "ops"))
        ));
        tools.add(toolDef(
                "commit_preview",
                "Atomically commit a staged preview candidate into the voxel scene and push an undo snapshot.",
                schemaObj(Map.of(
                        "op_id", prop("string", "Unique stable operation ID"),
                        "preview_id", prop("string", "Preview ID returned by preview_voxel_ops"),
                        "expected_revision", prop("integer", "Expected current scene revision guard")
                ), List.of("op_id", "preview_id"))
        ));
        tools.add(toolDef(
                "discard_preview",
                "Discard a staged preview candidate without mutating the scene.",
                schemaObj(Map.of(
                        "op_id", prop("string", "Unique stable operation ID"),
                        "preview_id", prop("string", "Preview ID to discard")
                ), List.of("op_id", "preview_id"))
        ));
        tools.add(toolDef(
                "get_op_receipt",
                "Look up the cached result of a previous side-effecting operation by op_id.",
                schemaObj(Map.of(
                        "op_id", prop("string", "Operation ID to query")
                ), List.of("op_id"))
        ));
        tools.add(toolDef(
                "get_scene_summary",
                "Read committed scene revision, layer counts, total voxels, palette counts, undo/redo depth, and pending previews.",
                schemaObj(Map.of(), List.of())
        ));
        tools.add(toolDef(
                "undo_scene",
                "Undo the latest committed scene change.",
                schemaObj(Map.of(
                        "op_id", prop("string", "Unique stable operation ID"),
                        "expected_revision", prop("integer", "Expected current scene revision guard")
                ), List.of("op_id"))
        ));
        tools.add(toolDef(
                "redo_scene",
                "Redo the most recently undone scene change.",
                schemaObj(Map.of(
                        "op_id", prop("string", "Unique stable operation ID"),
                        "expected_revision", prop("integer", "Expected current scene revision guard")
                ), List.of("op_id"))
        ));
        tools.add(toolDef(
                "clear_scene",
                "Clear all committed layers and pending previews (undoable).",
                schemaObj(Map.of(
                        "op_id", prop("string", "Unique stable operation ID"),
                        "expected_revision", prop("integer", "Expected current scene revision guard")
                ), List.of("op_id"))
        ));
        tools.add(toolDef(
                "export_litematic",
                "Export committed VoxelScene blocks as a standard Litematica .litematic schematic file in the Minecraft schematics folder.",
                schemaObj(Map.of(
                        "name", prop("string", "Schematic file name (without or with .litematic suffix)"),
                        "author", prop("string", "Optional author metadata (default Aedix)"),
                        "description", prop("string", "Optional schematic description"),
                        "tight_bounds", prop("boolean", "Trim exported region to tight non-empty block bounds (default true)")
                ), List.of("name"))
        ));
        Map<String, Object> importLitProps = new LinkedHashMap<>();
        importLitProps.put("name", prop("string", "Schematic file name in the schematics folder (with or without .litematic suffix)"));
        importLitProps.put("layer_id", prop("string", "Target VoxelScene layer ID (default 'imported')"));
        importLitProps.put("offset", propArray("Optional local [dx, dy, dz] offset for placing/assembling multiple schematics"));
        importLitProps.put("replace_layer", prop("boolean", "Replace existing blocks in target layer (default true)"));
        importLitProps.put("auto_commit", prop("boolean", "Immediately commit staged preview into VoxelScene (default false)"));
        importLitProps.put("op_id", prop("string", "Optional stable operation ID for idempotency"));
        importLitProps.put("expected_revision", prop("integer", "Optional expected scene revision guard"));
        tools.add(toolDef(
                "import_litematic",
                "Import a standard Litematica .litematic schematic file from the schematics folder into a VoxelScene layer for preview, editing, transformation, or multi-blueprint assembly.",
                schemaObj(importLitProps, List.of("name"))
        ));
        Map<String, Object> importWorldProps = new LinkedHashMap<>();
        importWorldProps.put("min", propArray("Optional inclusive world [x, y, z] min corner (paired with max)"));
        importWorldProps.put("max", propArray("Optional inclusive world [x, y, z] max corner (paired with min)"));
        importWorldProps.put("center", propArray("Optional world [x, y, z] center when min/max are omitted (defaults to scene origin)"));
        importWorldProps.put("radius_xz", prop("integer", "XZ half-extent around center when min/max are omitted (0..24, default 8)"));
        importWorldProps.put("radius_y", prop("integer", "Y half-extent around center when min/max are omitted (0..24, default 8)"));
        importWorldProps.put("layer_id", prop("string", "Target VoxelScene layer ID (default 'world_import')"));
        importWorldProps.put("include_states", prop("boolean", "Preserve full block state properties e.g. stairs/doors/logs (default true)"));
        importWorldProps.put("include_blocks", propArray("Optional whitelist of base block IDs to import"));
        importWorldProps.put("exclude_blocks", propArray("Optional blacklist of base block IDs to skip"));
        importWorldProps.put("rebase_origin", prop("boolean", "Rebase scene_origin to region min corner so imported structure starts at local (0,0,0) (default true)"));
        importWorldProps.put("replace_layer", prop("boolean", "Replace existing blocks in target layer (default true)"));
        importWorldProps.put("auto_commit", prop("boolean", "Immediately commit staged preview into VoxelScene (default false)"));
        importWorldProps.put("op_id", prop("string", "Optional stable operation ID for idempotency"));
        importWorldProps.put("expected_revision", prop("integer", "Optional expected scene revision guard"));
        tools.add(toolDef(
                "import_world_region",
                "Scan an existing 3D region of the live Minecraft world and import its non-air blocks (with full block states) into a VoxelScene layer for renovation, interior design, rotation, or .litematic export.",
                schemaObj(importWorldProps, List.of())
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
        tools.add(toolDef(
                "rollback_world_build",
                "Restore the live Minecraft world to its pre-build state from the latest or specified rollback snapshot.",
                schemaObj(Map.of(
                        "snapshot_id", prop("string", "Optional snapshot ID returned by apply_to_world (defaults to latest)"),
                        "blocks_per_tick", prop("integer", "Rate limit in blocks per client tick (1..64, default 8)")
                ), List.of())
        ));
        Map<String, Object> fillBoxProps = new LinkedHashMap<>();
        fillBoxProps.put("min", propArray("World [x, y, z] first corner (paired with max; omit both to use active selection)"));
        fillBoxProps.put("max", propArray("World [x, y, z] opposite corner (paired with min; coordinates are auto-normalized)"));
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
                "domain_describe",
                "Inspect progressive capability domains (script, geometry, palette, lint) and their detailed action schemas.",
                schemaObj(Map.of(
                        "domain", prop("string", "Optional domain name (script, geometry, palette, lint). Omit to list all domains.")
                ), List.of())
        ));
        tools.add(toolDef(
                "domain_call",
                "Invoke an action inside a progressive capability domain (script, geometry, palette, lint). Call domain_describe first to inspect schemas.",
                schemaObj(Map.of(
                        "domain", prop("string", "Target domain name (script, geometry, palette, lint)"),
                        "action", prop("string", "Action name within the domain"),
                        "arguments", Map.of("type", "object", "description", "Action-specific JSON arguments")
                ), List.of("domain", "action"))
        ));
        Map<String, Object> capProps = new LinkedHashMap<>();
        capProps.put("view", prop("string", "Preset camera angle: iso_ne (default), iso_nw, iso_se, iso_sw, front, back, left, right, top, eye"));
        capProps.put("views", propArray("Optional list of 2..4 preset angles to render a labeled multi-angle contact sheet PNG"));
        capProps.put("mode", prop("string", "Render mode: textured (default), clay, diff, or slope (terrain slope/cliff heatmap with highlighted build)"));
        capProps.put("yaw", prop("number", "Optional custom camera yaw degrees"));
        capProps.put("pitch", prop("number", "Optional custom camera pitch degrees (-85..89)"));
        capProps.put("zoom", prop("number", "Optional zoom multiplier (0.25..6.0, default 1.0)"));
        capProps.put("focus", propArray("Optional [x,y,z] selection-local focus coordinate for close-up inspection"));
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
            case "aedix://site/terrain" -> buildSiteTerrain(new JsonObject());
            case "aedix://scene/summary" -> buildSceneSummary();
            default -> throw new AedixException(ErrorCode.INVALID_ARGUMENT, "Unknown resource URI: " + uri);
        };
    }

    public Map<String, Object> callTool(String name, JsonObject args) {
        JsonObject safeArgs = args == null ? new JsonObject() : args;
        return switch (name) {
            case "get_session_status" -> buildSessionStatus();
            case "set_scene_origin" -> handleSetSceneOrigin(safeArgs);
            case "get_site_terrain" -> buildSiteTerrain(safeArgs);
            case "scan_world_blocks" -> handleScanWorldBlocks(safeArgs);
            case "preview_voxel_ops" -> handlePreviewVoxelOps(safeArgs);
            case "commit_preview" -> handleCommitPreview(safeArgs);
            case "discard_preview" -> handleDiscardPreview(safeArgs);
            case "get_op_receipt" -> handleGetOpReceipt(safeArgs);
            case "get_scene_summary" -> buildSceneSummary();
            case "undo_scene" -> service.scene().undo(reqString(safeArgs, "op_id"), optLong(safeArgs, "expected_revision"));
            case "redo_scene" -> service.scene().redo(reqString(safeArgs, "op_id"), optLong(safeArgs, "expected_revision"));
            case "clear_scene" -> service.scene().clear(reqString(safeArgs, "op_id"), optLong(safeArgs, "expected_revision"));
            case "export_litematic" -> service.exportLitematic(
                    reqString(safeArgs, "name"),
                    optString(safeArgs, "author", "Aedix"),
                    optString(safeArgs, "description", ""),
                    optBool(safeArgs, "tight_bounds", true)
            );
            case "import_litematic" -> handleImportLitematic(safeArgs);
            case "import_world_region" -> handleImportWorldRegion(safeArgs);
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
            case "rollback_world_build" -> service.rollbackWorldBuild(
                    optString(safeArgs, "snapshot_id", null),
                    optIntegerObj(safeArgs, "blocks_per_tick")
            );
            case "fill_world_box" -> handleFillWorldBox(safeArgs);
            case "domain_describe" -> domainDispatcher.describe(optString(safeArgs, "domain", null));
            case "domain_call" -> domainDispatcher.call(
                    reqString(safeArgs, "domain"),
                    reqString(safeArgs, "action"),
                    optObject(safeArgs, "arguments")
            );
            case "capture_preview" -> handleCapturePreview(safeArgs);
            default -> throw new AedixException(ErrorCode.INVALID_ARGUMENT, "Unknown tool: " + name);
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

    private Map<String, Object> handleSetSceneOrigin(JsonObject args) {
        BlockCoord explicit = optCoord(args, "origin");
        boolean useTarget = optBool(args, "use_player_target", false);
        boolean useFeet = optBool(args, "use_player_feet", false);

        BlockCoord targetOrigin;
        if (explicit != null) {
            targetOrigin = explicit;
        } else if (useTarget || useFeet) {
            AedixService.PlayerContext player = service.readPlayerContext();
            if (!player.inWorld()) {
                throw new AedixException(ErrorCode.NO_WORLD, "No Minecraft world is currently loaded");
            }
            if (useTarget && player.targetBlock().isPresent()) {
                targetOrigin = player.targetBlock().get();
            } else if (player.position().isPresent()) {
                targetOrigin = player.position().get();
            } else {
                throw new AedixException(ErrorCode.NO_WORLD, "Unable to determine player position");
            }
        } else {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                    "Provide origin [x, y, z], use_player_target=true, or use_player_feet=true");
        }

        BlockCoord applied = service.setSceneOrigin(targetOrigin);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scene_origin", List.of(applied.x(), applied.y(), applied.z()));
        out.put("origin_version", service.originVersion());
        out.put("unconstrained_mode", service.selection().snapshot().region().isEmpty());
        return out;
    }

    private Map<String, Object> buildSiteTerrain(JsonObject args) {
        BlockCoord explicitCenter = optCoord(args, "center");
        String anchor = optString(args, "anchor", null);
        Integer explicitRadius = optIntegerObj(args, "radius");
        TerrainSnapshot snap;
        if (explicitCenter != null || explicitRadius != null || (anchor != null && !anchor.isBlank())) {
            BlockCoord center = explicitCenter;
            if (center == null) {
                String mode = anchor == null ? "origin" : anchor.trim().toLowerCase();
                center = switch (mode) {
                    case "player" -> {
                        AedixService.PlayerContext p = service.readPlayerContext();
                        yield p.position().orElseGet(service::effectiveOrigin);
                    }
                    case "crosshair" -> {
                        AedixService.PlayerContext p = service.readPlayerContext();
                        yield p.targetBlock().or(() -> p.position()).orElseGet(service::effectiveOrigin);
                    }
                    case "origin", "" -> service.effectiveOrigin();
                    default -> throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                            "Invalid anchor: " + anchor + " (use 'origin', 'player', or 'crosshair')");
                };
            }
            int radius = explicitRadius == null ? 16 : Math.max(1, Math.min(48, explicitRadius));
            RegionBox box = new RegionBox(
                    new BlockCoord(center.x() - radius, center.y() - 48, center.z() - radius),
                    new BlockCoord(center.x() + radius, center.y() + 36, center.z() + radius)
            );
            snap = service.sampleSiteTerrain(box);
        } else {
            snap = service.sampleActiveSiteTerrain();
        }
        int sizeX = snap.region().sizeX();
        int sizeZ = snap.region().sizeZ();

        int minX = optInt(args, "min_x", 0);
        int maxX = optInt(args, "max_x", sizeX - 1);
        int minZ = optInt(args, "min_z", 0);
        int maxZ = optInt(args, "max_z", sizeZ - 1);
        boolean includeBlockStats = optBool(args, "include_block_stats", true);
        boolean includeSiteAnalysis = optBool(args, "include_site_analysis", true);
        boolean includeRawGrid = optBool(args, "include_raw_grid", true);

        if (minX < 0 || maxX >= sizeX || minX > maxX || minZ < 0 || maxZ >= sizeZ || minZ > maxZ) {
            throw new AedixException(ErrorCode.OUT_OF_BOUNDS,
                    "Sub-window [" + minX + ".." + maxX + ", " + minZ + ".." + maxZ
                            + "] is outside sampled footprint " + sizeX + "x" + sizeZ);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dimension", snap.dimensionId());
        out.put("region", regionToMap(snap.region()));
        out.put("window", Map.of("min_x", minX, "max_x", maxX, "min_z", minZ, "max_z", maxZ));
        out.put("min_ground_y", snap.groundColumns() == 0 ? null : snap.minGroundY());
        out.put("max_ground_y", snap.groundColumns() == 0 ? null : snap.maxGroundY());
        out.put("slope_span", snap.slopeSpan());
        out.put("ground_columns", snap.groundColumns());
        out.put("water_columns", snap.waterColumns());
        out.put("vegetation_filtered", snap.vegetationFilteredCount());
        if (includeSiteAnalysis) {
            out.put("site_analysis", io.github.oftx.aedix.core.terrain.SiteAnalyzer.analyze(snap).toMap());
        }
        if (includeRawGrid) {
            List<List<Integer>> heights = new ArrayList<>();
            List<List<Boolean>> water = new ArrayList<>();
            for (int lx = minX; lx <= maxX; lx++) {
                List<Integer> hRow = new ArrayList<>();
                List<Boolean> wRow = new ArrayList<>();
                for (int lz = minZ; lz <= maxZ; lz++) {
                    int gy = snap.groundY(lx, lz);
                    hRow.add(gy == TerrainSnapshot.NO_GROUND ? null : gy);
                    wRow.add(snap.isWater(lx, lz));
                }
                heights.add(hRow);
                water.add(wRow);
            }
            out.put("height_map", heights);
            out.put("water_mask", water);
        }
        if (includeBlockStats) {
            out.put("surface_block_counts", snap.surfaceBlockCounts());
        }
        return out;
    }

    private Map<String, Object> handleScanWorldBlocks(JsonObject args) {
        BlockCoord min = optCoord(args, "min");
        BlockCoord max = optCoord(args, "max");
        RegionBox region;
        if (min != null || max != null) {
            if (min == null || max == null) {
                throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                        "Both min and max [x, y, z] must be provided together");
            }
            region = new RegionBox(min, max);
        } else {
            BlockCoord center = optCoord(args, "center");
            if (center == null) {
                center = service.effectiveOrigin();
            }
            int radiusXz = Math.max(0, Math.min(24, optInt(args, "radius_xz", 8)));
            int radiusY = Math.max(0, Math.min(24, optInt(args, "radius_y", 8)));
            region = new RegionBox(
                    new BlockCoord(center.x() - radiusXz, center.y() - radiusY, center.z() - radiusXz),
                    new BlockCoord(center.x() + radiusXz, center.y() + radiusY, center.z() + radiusXz)
            );
        }

        boolean includeAir = optBool(args, "include_air", false);
        boolean includeStates = optBool(args, "include_states", false);
        boolean surfaceOnly = optBool(args, "surface_only", false);
        io.github.oftx.aedix.core.terrain.ScanEncoder.Format format;
        try {
            format = io.github.oftx.aedix.core.terrain.ScanEncoder.Format.parse(optString(args, "format", "points"));
        } catch (IllegalArgumentException ex) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, ex.getMessage());
        }
        Set<String> includeBlocks = new LinkedHashSet<>(optStringList(args, "include_blocks"));
        Set<String> excludeBlocks = new LinkedHashSet<>(optStringList(args, "exclude_blocks"));
        int maxBlocks = optInt(args, "max_blocks", WorldBlockScanner.DEFAULT_MAX_BLOCKS);

        WorldBlockScanner.ScanResult res = service.scanWorldBlocks(
                region, includeAir, includeStates, includeBlocks, excludeBlocks, maxBlocks, surfaceOnly, format
        );

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dimension", res.dimensionId());
        out.put("region", regionToMap(res.region()));
        out.put("scanned_volume", res.scannedVolume());
        out.put("include_air", res.includeAir());
        out.put("include_states", res.includeStates());
        out.put("surface_only", res.surfaceOnly());
        out.put("format", res.format().name().toLowerCase());
        out.put("palette", res.palette());
        out.put("palette_counts", res.paletteCounts());
        out.put("returned_blocks", res.blocks().size());
        out.put("total_matching_blocks", res.totalMatchingBlocks());
        out.put("truncated", res.truncated());
        if (res.format() == io.github.oftx.aedix.core.terrain.ScanEncoder.Format.CUBOIDS) {
            out.put("cuboids", res.blocks());
        } else {
            out.put("blocks", res.blocks());
        }
        return out;
    }

    private Map<String, Object> handleImportLitematic(JsonObject args) {
        String name = reqString(args, "name");
        String layerId = optString(args, "layer_id", "imported");
        BlockCoord offset = optCoord(args, "offset");
        boolean replaceLayer = optBool(args, "replace_layer", true);
        boolean autoCommit = optBool(args, "auto_commit", false);
        String opId = optString(args, "op_id", null);
        Long expectedRevision = optLong(args, "expected_revision");
        return service.importLitematic(name, layerId, offset, replaceLayer, opId, expectedRevision, autoCommit);
    }

    private Map<String, Object> handleImportWorldRegion(JsonObject args) {
        BlockCoord min = optCoord(args, "min");
        BlockCoord max = optCoord(args, "max");
        RegionBox region;
        if (min != null || max != null) {
            if (min == null || max == null) {
                throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                        "Both min and max [x, y, z] must be provided together");
            }
            region = new RegionBox(min, max);
        } else {
            BlockCoord center = optCoord(args, "center");
            if (center == null) {
                center = service.effectiveOrigin();
            }
            int radiusXz = Math.max(0, Math.min(24, optInt(args, "radius_xz", 8)));
            int radiusY = Math.max(0, Math.min(24, optInt(args, "radius_y", 8)));
            region = new RegionBox(
                    new BlockCoord(center.x() - radiusXz, center.y() - radiusY, center.z() - radiusXz),
                    new BlockCoord(center.x() + radiusXz, center.y() + radiusY, center.z() + radiusXz)
            );
        }

        String layerId = optString(args, "layer_id", "world_import");
        boolean includeStates = optBool(args, "include_states", true);
        Set<String> includeBlocks = new LinkedHashSet<>(optStringList(args, "include_blocks"));
        Set<String> excludeBlocks = new LinkedHashSet<>(optStringList(args, "exclude_blocks"));
        boolean rebaseOrigin = optBool(args, "rebase_origin", true);
        boolean replaceLayer = optBool(args, "replace_layer", true);
        boolean autoCommit = optBool(args, "auto_commit", false);
        String opId = optString(args, "op_id", null);
        Long expectedRevision = optLong(args, "expected_revision");

        return service.importWorldRegion(
                region,
                layerId,
                includeStates,
                includeBlocks,
                excludeBlocks,
                rebaseOrigin,
                replaceLayer,
                opId,
                expectedRevision,
                autoCommit
        );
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

    private Map<String, Object> handlePreviewVoxelOps(JsonObject args) {
        String opId = reqString(args, "op_id");
        Long expectedRevision = optLong(args, "expected_revision");
        String layerId = reqString(args, "layer_id");
        boolean replaceLayer = optBool(args, "replace_layer", false);
        boolean autoConnect = optBool(args, "auto_connect", true);
        boolean includeWorldNeighbors = optBool(args, "include_world_neighbors", false);
        boolean updateWorldNeighbors = optBool(args, "update_world_neighbors", includeWorldNeighbors);
        boolean preserveExplicitStates = optBool(args, "preserve_explicit_states", true);
        List<VoxelOp> ops = parseOps(args);
        SelectionState sel = service.selection().snapshot();
        BlockCoord origin = service.effectiveOrigin();

        AedixService.AutoConnectWithWorldResult[] acHolder = new AedixService.AutoConnectWithWorldResult[1];
        java.util.function.Function<Map<BlockCoord, String>, Map<BlockCoord, String>> postProcessor = null;
        if (autoConnect) {
            Map<BlockCoord, String> otherLayersContext = service.scene().mergedBlocksExcludingLayer(layerId);
            postProcessor = candidateLayer -> {
                if (candidateLayer.isEmpty()) {
                    return candidateLayer;
                }
                AedixService.AutoConnectWithWorldResult ac = service.autoConnectBlocks(
                        candidateLayer,
                        otherLayersContext,
                        sel,
                        origin,
                        includeWorldNeighbors,
                        updateWorldNeighbors,
                        preserveExplicitStates
                );
                acHolder[0] = ac;
                return ac.result().updatedLayerBlocks();
            };
        }

        Map<String, Object> raw = service.scene().previewOps(
                opId, expectedRevision, layerId, replaceLayer, ops, sel, origin, postProcessor
        );

        // Automatically attach fast geometric & block-ID lint warnings on the staged preview
        var display = service.scene().collectDisplayVoxels(true);
        Map<BlockCoord, String> merged = new LinkedHashMap<>(display.size());
        for (var e : display.entrySet()) {
            merged.put(e.getKey(), e.getValue().blockState());
        }
        java.util.function.Predicate<String> knownBlockCheck = service.worldReader() != null
                ? service.worldReader()::isKnownBlockId
                : null;
        List<String> lintWarnings = io.github.oftx.aedix.core.lint.ArchitecturalLinter.quickPreviewWarnings(merged, knownBlockCheck, 12);
        if (lintWarnings.isEmpty() && acHolder[0] == null) {
            return raw;
        }
        Map<String, Object> enriched = new LinkedHashMap<>(raw);
        if (acHolder[0] != null) {
            enriched.put("auto_connected", true);
            enriched.put("auto_connect_states_fixed", acHolder[0].result().totalUpdated());
            enriched.put("chests_updated", acHolder[0].result().chestsUpdated());
            enriched.put("include_world_neighbors", includeWorldNeighbors);
            enriched.put("update_world_neighbors", includeWorldNeighbors && updateWorldNeighbors);
            enriched.put("world_neighbors_sampled", acHolder[0].worldNeighborsSampled());
            enriched.put("world_neighbors_updated", acHolder[0].worldNeighborsUpdated());
        }
        if (!lintWarnings.isEmpty()) {
            List<String> combined = new ArrayList<>();
            Object existingWarnings = raw.get("warnings");
            if (existingWarnings instanceof List<?> list) {
                for (Object w : list) {
                    if (w != null) combined.add(w.toString());
                }
            }
            combined.addAll(lintWarnings);
            enriched.put("warnings", List.copyOf(combined));
        }
        return enriched;
    }

    private Map<String, Object> handleCommitPreview(JsonObject args) {
        String opId = reqString(args, "op_id");
        String previewId = reqString(args, "preview_id");
        Long expectedRevision = optLong(args, "expected_revision");
        SelectionState sel = service.selection().snapshot();
        return service.scene().commitPreview(opId, previewId, expectedRevision, sel, service.effectiveOrigin());
    }

    private Map<String, Object> handleDiscardPreview(JsonObject args) {
        String opId = reqString(args, "op_id");
        String previewId = reqString(args, "preview_id");
        return service.scene().discardPreview(opId, previewId);
    }

    private Map<String, Object> handleGetOpReceipt(JsonObject args) {
        String opId = reqString(args, "op_id");
        OpReceipt receipt = service.scene().findReceipt(opId).orElse(null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("found", receipt != null);
        out.put("op_id", opId);
        if (receipt != null) {
            out.put("action", receipt.action());
            out.put("scene_revision", receipt.sceneRevision());
            out.put("timestamp_ms", receipt.timestampMs());
            out.put("result", receipt.result());
        }
        return out;
    }

    private Map<String, Object> buildSceneSummary() {
        SceneSummary s = service.scene().summary();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scene_revision", s.revision());
        out.put("layers", s.layerIds());
        out.put("layer_block_counts", s.layerBlockCounts());
        out.put("total_voxels", s.totalVoxels());
        out.put("palette_counts", s.paletteCounts());
        out.put("undo_depth", s.undoDepth());
        out.put("redo_depth", s.redoDepth());
        out.put("pending_previews", s.pendingPreviewIds());
        return out;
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
        out.put("mode", mode.name().toLowerCase());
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

    private static List<VoxelOp> parseOps(JsonObject args) {
        JsonElement el = args.get("ops");
        if (el == null || !el.isJsonArray()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "ops must be a JSON array");
        }
        JsonArray arr = el.getAsJsonArray();
        List<VoxelOp> ops = new ArrayList<>(arr.size());
        for (JsonElement item : arr) {
            if (!item.isJsonObject()) {
                throw new AedixException(ErrorCode.INVALID_ARGUMENT, "Each op must be a JSON object");
            }
            JsonObject obj = item.getAsJsonObject();
            String type = reqString(obj, "type");
            ops.add(switch (type) {
                case "fill_box" -> new VoxelOp.FillBox(reqCoord(obj, "from"), reqCoord(obj, "to"), reqString(obj, "block"));
                case "hollow_box" -> new VoxelOp.HollowBox(reqCoord(obj, "from"), reqCoord(obj, "to"), reqString(obj, "block"));
                case "set_block" -> new VoxelOp.SetBlock(reqCoord(obj, "pos"), reqString(obj, "block"));
                case "clear_box" -> new VoxelOp.ClearBox(reqCoord(obj, "from"), reqCoord(obj, "to"));
                default -> throw new AedixException(ErrorCode.INVALID_ARGUMENT, "Unsupported op type: " + type);
            });
        }
        return ops;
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

    private static JsonObject optObject(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return new JsonObject();
        }
        if (!el.isJsonObject()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, key + " must be a JSON object");
        }
        return el.getAsJsonObject();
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

    private static Map<String, Object> propArray(String description) {
        return Map.of("type", "array", "description", description);
    }
}
