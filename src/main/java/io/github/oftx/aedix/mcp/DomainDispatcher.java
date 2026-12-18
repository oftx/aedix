package io.github.oftx.aedix.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixException.ErrorCode;
import io.github.oftx.aedix.core.AedixService;
import io.github.oftx.aedix.core.geometry.AutoConnector;
import io.github.oftx.aedix.core.geometry.LayerTransformer;
import io.github.oftx.aedix.core.lint.ArchitecturalLinter;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.core.palette.PaletteService;
import io.github.oftx.aedix.core.scene.OpReceipt;
import io.github.oftx.aedix.core.scene.SceneSummary;
import io.github.oftx.aedix.core.scene.VoxelOp;
import io.github.oftx.aedix.core.script.AedixScriptEngine;
import io.github.oftx.aedix.core.script.AedixScriptEngine.ScriptLimits;
import io.github.oftx.aedix.core.selection.SelectionState;
import io.github.oftx.aedix.core.terrain.ScanEncoder;
import io.github.oftx.aedix.core.terrain.SiteAnalyzer;
import io.github.oftx.aedix.core.terrain.TerrainSampler;
import io.github.oftx.aedix.core.terrain.TerrainSnapshot;
import io.github.oftx.aedix.core.terrain.WorldBlockScanner;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Progressive capability domain router behind {@code domain_describe} and {@code domain_call}.
 * Exposes seven domains: {@code world}, {@code scene}, {@code io}, {@code script},
 * {@code geometry}, {@code palette}, and {@code lint}.
 */
public final class DomainDispatcher {

    private static final String AVAILABLE_DOMAINS = "world, scene, io, script, geometry, palette, lint";

    private final AedixService service;

    public DomainDispatcher(AedixService service) {
        this.service = Objects.requireNonNull(service, "service");
    }

    public Map<String, Object> describe(String domain) {
        return describe(domain, null);
    }

    public Map<String, Object> describe(String domain, String query) {
        boolean hasDomain = domain != null && !domain.isBlank();
        boolean hasQuery = query != null && !query.isBlank();

        if (hasDomain) {
            return switch (domain.trim().toLowerCase(Locale.ROOT)) {
                case "world" -> describeWorld();
                case "scene" -> describeScene();
                case "io" -> describeIo();
                case "script" -> describeScript();
                case "geometry" -> describeGeometry();
                case "palette" -> describePalette();
                case "lint" -> describeLint();
                default -> throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                        "Unknown domain: " + domain + ". Available domains: " + AVAILABLE_DOMAINS
                                + ". Call domain_describe() to list all domains.");
            };
        }

        if (hasQuery) {
            return searchDomains(query.trim());
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("domains", List.of(
                Map.of(
                        "name", "world",
                        "summary", "Read live Minecraft terrain, scan 3D world blocks (surface/cuboids), and move scene origin.",
                        "actions", List.of("get_site_terrain", "scan_world_blocks", "set_scene_origin")
                ),
                Map.of(
                        "name", "scene",
                        "summary", "Transactional voxel scene staging, commits, undo/redo/clear, summary, and idempotency receipts.",
                        "actions", List.of("preview_voxel_ops", "commit_preview", "discard_preview", "undo_scene", "redo_scene", "clear_scene", "get_scene_summary", "get_op_receipt")
                ),
                Map.of(
                        "name", "io",
                        "summary", "Import/export Litematica .litematic schematics and import existing live-world 3D regions into layers.",
                        "actions", List.of("import_litematic", "export_litematic", "import_world_region")
                ),
                Map.of(
                        "name", "script",
                        "summary", "Sandboxed procedural building script engine with terrain queries, palette helpers, auto-connect, auto-commit, and quick lint.",
                        "actions", List.of("run_script")
                ),
                Map.of(
                        "name", "geometry",
                        "summary", "Atomic layer/scene transforms (translate, rotate_y, mirror) and automatic block-state connection fixing (including live-world bidirectional updates).",
                        "actions", List.of("transform_layer", "transform_scene", "auto_connect")
                ),
                Map.of(
                        "name", "palette",
                        "summary", "OKLab perceptual material gradients, exact Minecraft block-family lookups, theme presets, and survival material bills.",
                        "actions", List.of("gradient", "family", "presets", "bill")
                ),
                Map.of(
                        "name", "lint",
                        "summary", "Headless architectural linter checking floating blocks, headroom, reachability, multiblock pairing, and terrain fit.",
                        "actions", List.of("check_scene")
                )
        ));
        out.put("usage", "Call domain_describe(domain='...') for full action schemas, domain_describe(query='...') to search actions by keyword, then domain_call(domain, action, arguments) to execute.");
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> searchDomains(String rawQuery) {
        String[] tokens = rawQuery.toLowerCase(Locale.ROOT).split("\\s+");
        List<Map<String, Object>> allSpecs = List.of(
                describeWorld(),
                describeScene(),
                describeIo(),
                describeScript(),
                describeGeometry(),
                describePalette(),
                describeLint()
        );
        List<Map<String, Object>> matches = new ArrayList<>();
        for (Map<String, Object> spec : allSpecs) {
            String domainName = String.valueOf(spec.get("domain"));
            String domainDesc = String.valueOf(spec.get("description"));
            List<Map<String, Object>> actions = (List<Map<String, Object>>) spec.get("actions");
            if (actions == null) {
                continue;
            }
            for (Map<String, Object> act : actions) {
                String haystack = (domainName + " " + domainDesc + " " + act.toString()).toLowerCase(Locale.ROOT);
                boolean allMatch = true;
                for (String tok : tokens) {
                    if (!tok.isBlank() && !haystack.contains(tok)) {
                        allMatch = false;
                        break;
                    }
                }
                if (allMatch) {
                    Map<String, Object> hit = new LinkedHashMap<>();
                    hit.put("domain", domainName);
                    hit.putAll(act);
                    matches.add(hit);
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("query", rawQuery);
        out.put("match_count", matches.size());
        out.put("matches", matches);
        if (matches.isEmpty()) {
            out.put("hint", "No actions matched '" + rawQuery + "'. Call domain_describe() without arguments to list all domains (" + AVAILABLE_DOMAINS + ").");
        }
        return out;
    }

    public Map<String, Object> call(String domain, String action, JsonObject args) {
        if (domain == null || domain.isBlank()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                    "domain is required. Available domains: " + AVAILABLE_DOMAINS);
        }
        if (action == null || action.isBlank()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                    "action is required. Call domain_describe(domain='" + domain.trim().toLowerCase(Locale.ROOT) + "') to inspect available actions.");
        }
        JsonObject safeArgs = args == null ? new JsonObject() : args;
        String d = domain.trim().toLowerCase(Locale.ROOT);
        String a = action.trim().toLowerCase(Locale.ROOT);

        return switch (d) {
            case "world" -> switch (a) {
                case "get_site_terrain" -> handleSiteTerrain(safeArgs);
                case "scan_world_blocks" -> handleScanWorldBlocks(safeArgs);
                case "set_scene_origin" -> handleSetSceneOrigin(safeArgs);
                default -> throw unknownAction(d, a);
            };
            case "scene" -> switch (a) {
                case "preview_voxel_ops" -> handlePreviewVoxelOps(safeArgs);
                case "commit_preview" -> handleCommitPreview(safeArgs);
                case "discard_preview" -> handleDiscardPreview(safeArgs);
                case "undo_scene" -> service.scene().undo(reqString(safeArgs, "op_id"), optLong(safeArgs, "expected_revision"));
                case "redo_scene" -> service.scene().redo(reqString(safeArgs, "op_id"), optLong(safeArgs, "expected_revision"));
                case "clear_scene" -> service.scene().clear(reqString(safeArgs, "op_id"), optLong(safeArgs, "expected_revision"));
                case "get_scene_summary" -> handleSceneSummary();
                case "get_op_receipt" -> handleGetOpReceipt(safeArgs);
                default -> throw unknownAction(d, a);
            };
            case "io" -> switch (a) {
                case "import_litematic" -> handleImportLitematic(safeArgs);
                case "export_litematic" -> service.exportLitematic(
                        reqString(safeArgs, "name"),
                        optString(safeArgs, "author", "Aedix"),
                        optString(safeArgs, "description", ""),
                        optBool(safeArgs, "tight_bounds", true)
                );
                case "import_world_region" -> handleImportWorldRegion(safeArgs);
                default -> throw unknownAction(d, a);
            };
            case "script" -> switch (a) {
                case "run_script" -> handleRunScript(safeArgs);
                default -> throw unknownAction(d, a);
            };
            case "geometry" -> switch (a) {
                case "transform_layer" -> handleTransformLayer(safeArgs);
                case "transform_scene" -> handleTransformScene(safeArgs);
                case "auto_connect" -> handleAutoConnect(safeArgs);
                default -> throw unknownAction(d, a);
            };
            case "palette" -> switch (a) {
                case "gradient" -> handleGradient(safeArgs);
                case "family" -> PaletteService.family(reqString(safeArgs, "block"));
                case "presets" -> PaletteService.presets(optString(safeArgs, "name", null));
                case "bill" -> handleBill(safeArgs);
                default -> throw unknownAction(d, a);
            };
            case "lint" -> switch (a) {
                case "check_scene" -> handleCheckScene(safeArgs);
                default -> throw unknownAction(d, a);
            };
            default -> throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                    "Unknown domain: " + domain + ". Available domains: " + AVAILABLE_DOMAINS
                            + ". Call domain_describe() to inspect domains.");
        };
    }

    // ==================== World Domain ====================

    Map<String, Object> handleSiteTerrain(JsonObject args) {
        BlockCoord explicitCenter = optCoord(args, "center", null);
        String anchor = optString(args, "anchor", null);
        Integer explicitRadius = optIntegerObj(args, "radius");
        TerrainSnapshot snap;
        if (explicitCenter != null || explicitRadius != null || (anchor != null && !anchor.isBlank())) {
            BlockCoord center = explicitCenter;
            if (center == null) {
                String mode = anchor == null ? "origin" : anchor.trim().toLowerCase(Locale.ROOT);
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
            out.put("site_analysis", SiteAnalyzer.analyze(snap).toMap());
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
        BlockCoord min = optCoord(args, "min", null);
        BlockCoord max = optCoord(args, "max", null);
        RegionBox region;
        if (min != null || max != null) {
            if (min == null || max == null) {
                throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                        "Both min and max [x, y, z] must be provided together");
            }
            region = new RegionBox(min, max);
        } else {
            BlockCoord center = optCoord(args, "center", null);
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
        ScanEncoder.Format format;
        try {
            format = ScanEncoder.Format.parse(optString(args, "format", "points"));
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
        out.put("format", res.format().name().toLowerCase(Locale.ROOT));
        out.put("palette", res.palette());
        out.put("palette_counts", res.paletteCounts());
        out.put("returned_blocks", res.blocks().size());
        out.put("total_matching_blocks", res.totalMatchingBlocks());
        out.put("truncated", res.truncated());
        if (res.format() == ScanEncoder.Format.CUBOIDS) {
            out.put("cuboids", res.blocks());
        } else {
            out.put("blocks", res.blocks());
        }
        return out;
    }

    private Map<String, Object> handleSetSceneOrigin(JsonObject args) {
        BlockCoord explicit = optCoord(args, "origin", null);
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

    // ==================== Scene Domain ====================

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

        List<String> lintWarnings = collectQuickPreviewLintWarnings();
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
        appendWarnings(enriched, raw, lintWarnings);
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

    Map<String, Object> handleSceneSummary() {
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

    // ==================== IO Domain ====================

    private Map<String, Object> handleImportLitematic(JsonObject args) {
        String name = reqString(args, "name");
        String layerId = optString(args, "layer_id", "imported");
        BlockCoord offset = optCoord(args, "offset", null);
        boolean replaceLayer = optBool(args, "replace_layer", true);
        boolean autoCommit = optBool(args, "auto_commit", false);
        String opId = optString(args, "op_id", null);
        Long expectedRevision = optLong(args, "expected_revision");
        return service.importLitematic(name, layerId, offset, replaceLayer, opId, expectedRevision, autoCommit);
    }

    private Map<String, Object> handleImportWorldRegion(JsonObject args) {
        BlockCoord min = optCoord(args, "min", null);
        BlockCoord max = optCoord(args, "max", null);
        RegionBox region;
        if (min != null || max != null) {
            if (min == null || max == null) {
                throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                        "Both min and max [x, y, z] must be provided together");
            }
            region = new RegionBox(min, max);
        } else {
            BlockCoord center = optCoord(args, "center", null);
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

    // ==================== Script Domain ====================

    private Map<String, Object> handleRunScript(JsonObject args) {
        String source = reqString(args, "script");
        boolean dryRun = optBool(args, "dry_run", false);
        int maxSteps = optInt(args, "max_steps", AedixScriptEngine.DEFAULT_MAX_STEPS);
        long timeoutMs = optLongPrimitive(args, "timeout_ms", AedixScriptEngine.DEFAULT_TIMEOUT_MS);

        SelectionState sel = service.selection().snapshot();
        RegionBox region = sel.region().orElse(null);
        BlockCoord origin = service.effectiveOrigin();
        TerrainSnapshot terrain = trySampleTerrain();

        AedixScriptEngine.ColumnSampler columnSampler = null;
        AedixScriptEngine.BlockSampler blockSampler = null;
        if (service.worldReader() != null) {
            int scanTop = origin.y() + 64;
            int scanBottom = origin.y() - 48;
            columnSampler = (wx, wz) -> service.dispatcher().callOnMainThread(() -> {
                if (!service.worldReader().isWorldLoaded()) {
                    return new TerrainSampler.ColumnSample(TerrainSnapshot.NO_GROUND, false, null, 0);
                }
                return TerrainSampler.sampleColumn(service.worldReader(), wx, wz, scanTop, scanBottom);
            }, service.config().mainThreadTimeoutMs());
            blockSampler = (wx, wy, wz) -> service.dispatcher().callOnMainThread(() -> {
                if (!service.worldReader().isWorldLoaded()) {
                    return "minecraft:air";
                }
                return service.worldReader().getBlockId(new BlockCoord(wx, wy, wz));
            }, service.config().mainThreadTimeoutMs());
        }

        ScriptLimits limits = new ScriptLimits(maxSteps, timeoutMs, AedixScriptEngine.DEFAULT_MAX_BLOCKS);
        AedixScriptEngine.ScriptResult result = AedixScriptEngine.execute(source, region, origin, terrain, columnSampler, blockSampler, limits);

        if (dryRun) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("dry_run", true);
            out.put("blocks_generated", result.blocks().size());
            out.put("steps_executed", result.stepsExecuted());
            out.put("elapsed_ms", result.elapsedMs());
            out.put("logs", result.logs());
            return out;
        }

        String opId = reqString(args, "op_id");
        String layerId = reqString(args, "layer_id");
        Long expectedRevision = optLong(args, "expected_revision");
        boolean replaceLayer = optBool(args, "replace_layer", true);
        boolean autoConnect = optBool(args, "auto_connect", true);
        boolean includeWorldNeighbors = optBool(args, "include_world_neighbors", false);
        boolean updateWorldNeighbors = optBool(args, "update_world_neighbors", includeWorldNeighbors);
        boolean preserveExplicitStates = optBool(args, "preserve_explicit_states", true);
        boolean autoCommit = optBool(args, "auto_commit", false);
        boolean includeLint = optBool(args, "include_lint", true);

        Map<BlockCoord, String> blocksToStage = result.blocks();
        AedixService.AutoConnectWithWorldResult autoConnectRes = null;
        if (autoConnect && !blocksToStage.isEmpty()) {
            Map<BlockCoord, String> sceneContext = replaceLayer
                    ? service.scene().mergedBlocksExcludingLayer(layerId)
                    : service.scene().mergedBlocks();
            autoConnectRes = service.autoConnectBlocks(
                    blocksToStage,
                    sceneContext,
                    sel,
                    origin,
                    includeWorldNeighbors,
                    updateWorldNeighbors,
                    preserveExplicitStates
            );
            blocksToStage = autoConnectRes.result().updatedLayerBlocks();
        }

        Map<String, Object> rawStaged = service.scene().previewBlockMap(
                opId,
                expectedRevision,
                layerId,
                replaceLayer,
                blocksToStage,
                sel,
                origin,
                "script.run_script",
                List.of()
        );
        Map<String, Object> staged = new LinkedHashMap<>(rawStaged);

        if (autoCommit) {
            String previewId = String.valueOf(staged.get("preview_id"));
            Map<String, Object> committed = service.scene().commitPreview(
                    opId + ":commit", previewId, service.scene().revision(), sel, origin
            );
            staged.put("committed", true);
            staged.put("scene_revision", committed.get("scene_revision"));
        } else {
            staged.put("committed", false);
        }

        if (includeLint) {
            List<String> lintWarnings = collectQuickPreviewLintWarnings();
            appendWarnings(staged, rawStaged, lintWarnings);
            staged.put("lint_warning_count", lintWarnings.size());
        }

        if (autoConnectRes != null) {
            staged.put("auto_connected", true);
            staged.put("total_states_fixed", autoConnectRes.result().totalUpdated());
            staged.put("chests_updated", autoConnectRes.result().chestsUpdated());
            staged.put("include_world_neighbors", includeWorldNeighbors);
            staged.put("update_world_neighbors", includeWorldNeighbors && updateWorldNeighbors);
            staged.put("world_neighbors_sampled", autoConnectRes.worldNeighborsSampled());
            staged.put("world_neighbors_updated", autoConnectRes.worldNeighborsUpdated());
        }
        staged.put("steps_executed", result.stepsExecuted());
        staged.put("elapsed_ms", result.elapsedMs());
        staged.put("logs", result.logs());
        return staged;
    }

    // ==================== Geometry Domain ====================

    private Map<String, Object> handleTransformLayer(JsonObject args) {
        String opId = reqString(args, "op_id");
        String sourceLayerId = reqString(args, "layer_id");
        String targetLayerId = optString(args, "target_layer_id", sourceLayerId);
        Long expectedRevision = optLong(args, "expected_revision");
        int rotateY = optInt(args, "rotate_y", 0);
        String mirror = optString(args, "mirror", "none");
        BlockCoord translate = optCoord(args, "translate", new BlockCoord(0, 0, 0));
        BlockCoord pivot = optCoord(args, "pivot", null);

        SelectionState sel = service.selection().snapshot();
        Map<BlockCoord, String> sourceBlocks = service.scene().layerBlocks(sourceLayerId);
        if (sourceBlocks.isEmpty()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                    "Layer '" + sourceLayerId + "' does not exist or is empty");
        }

        LayerTransformer.TransformResult transformed = LayerTransformer.transform(
                sourceBlocks, rotateY, mirror, translate, pivot
        );

        Map<String, Object> staged = new LinkedHashMap<>(service.scene().previewBlockMap(
                opId,
                expectedRevision,
                targetLayerId,
                true,
                transformed.blocks(),
                sel,
                service.effectiveOrigin(),
                "geometry.transform_layer",
                List.of()
        ));
        staged.put("source_layer_id", sourceLayerId);
        staged.put("rotate_y", transformed.rotateYDegrees());
        staged.put("mirror", transformed.mirrorAxis());
        staged.put("translate", List.of(translate.x(), translate.y(), translate.z()));
        staged.put("pivot", List.of(transformed.pivotUsed().x(), transformed.pivotUsed().y(), transformed.pivotUsed().z()));
        return staged;
    }

    private Map<String, Object> handleTransformScene(JsonObject args) {
        String opId = optString(args, "op_id", null);
        Long expectedRevision = optLong(args, "expected_revision");
        int rotateY = optInt(args, "rotate_y", 0);
        String mirror = optString(args, "mirror", "none");
        BlockCoord translate = optCoord(args, "translate", new BlockCoord(0, 0, 0));
        BlockCoord pivot = optCoord(args, "pivot", null);
        return service.transformScene(opId, expectedRevision, rotateY, mirror, translate, pivot);
    }

    private Map<String, Object> handleAutoConnect(JsonObject args) {
        String opId = reqString(args, "op_id");
        String layerId = reqString(args, "layer_id");
        Long expectedRevision = optLong(args, "expected_revision");
        boolean includeWorldNeighbors = optBool(args, "include_world_neighbors", false);
        boolean updateWorldNeighbors = optBool(args, "update_world_neighbors", includeWorldNeighbors);
        boolean preserveExplicitStates = optBool(args, "preserve_explicit_states", false);

        SelectionState sel = service.selection().snapshot();
        BlockCoord origin = service.effectiveOrigin();

        Map<BlockCoord, String> layerBlocks = service.scene().layerBlocks(layerId);
        if (layerBlocks.isEmpty()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                    "Layer '" + layerId + "' does not exist or is empty");
        }
        Map<BlockCoord, String> fullContext = service.scene().mergedBlocks();
        AedixService.AutoConnectWithWorldResult fixedWithWorld = service.autoConnectBlocks(
                layerBlocks,
                fullContext,
                sel,
                origin,
                includeWorldNeighbors,
                updateWorldNeighbors,
                preserveExplicitStates
        );
        AutoConnector.AutoConnectResult fixed = fixedWithWorld.result();

        Map<String, Object> staged = new LinkedHashMap<>(service.scene().previewBlockMap(
                opId,
                expectedRevision,
                layerId,
                true,
                fixed.updatedLayerBlocks(),
                sel,
                origin,
                "geometry.auto_connect",
                List.of()
        ));
        staged.put("stairs_updated", fixed.stairsUpdated());
        staged.put("fences_updated", fixed.fencesUpdated());
        staged.put("walls_updated", fixed.wallsUpdated());
        staged.put("panes_updated", fixed.panesUpdated());
        staged.put("doors_completed", fixed.doorsCompleted());
        staged.put("chests_updated", fixed.chestsUpdated());
        staged.put("total_states_fixed", fixed.totalUpdated());
        staged.put("include_world_neighbors", includeWorldNeighbors);
        staged.put("update_world_neighbors", includeWorldNeighbors && updateWorldNeighbors);
        staged.put("preserve_explicit_states", preserveExplicitStates);
        staged.put("world_neighbors_sampled", fixedWithWorld.worldNeighborsSampled());
        staged.put("world_neighbors_updated", fixedWithWorld.worldNeighborsUpdated());
        return staged;
    }

    // ==================== Palette Domain ====================

    private Map<String, Object> handleGradient(JsonObject args) {
        String from = reqString(args, "from_block");
        String to = reqString(args, "to_block");
        int steps = optInt(args, "steps", 5);
        String scope = optString(args, "scope", "survival");
        String tag = optString(args, "tag", null);
        return PaletteService.gradient(from, to, steps, scope, tag);
    }

    private Map<String, Object> handleBill(JsonObject args) {
        String layerId = optString(args, "layer_id", null);
        Map<BlockCoord, String> blocks;
        String scopeLabel;
        if (layerId != null && !layerId.isBlank()) {
            blocks = service.scene().layerBlocks(layerId);
            scopeLabel = "layer:" + layerId.trim();
        } else {
            blocks = service.scene().mergedBlocks();
            scopeLabel = "scene";
        }
        return PaletteService.materialBill(blocks, scopeLabel);
    }

    // ==================== Lint Domain ====================

    private Map<String, Object> handleCheckScene(JsonObject args) {
        String layerId = optString(args, "layer_id", null);
        int maxIssues = optInt(args, "max_issues", 50);
        Set<String> rules = parseStringSet(args, "rules");

        SelectionState sel = service.selection().snapshot();
        RegionBox region = sel.region().orElse(null);
        BlockCoord origin = service.effectiveOrigin();
        TerrainSnapshot terrain = trySampleTerrainAroundScene(2);

        Map<BlockCoord, String> blocks = (layerId != null && !layerId.isBlank())
                ? service.scene().layerBlocks(layerId)
                : service.scene().mergedBlocks();

        java.util.function.Predicate<String> knownBlockCheck = service.worldReader() != null
                ? service.worldReader()::isKnownBlockId
                : null;
        ArchitecturalLinter.LintReport report = ArchitecturalLinter.lint(blocks, region, origin, terrain, rules, maxIssues, knownBlockCheck);
        Map<String, Object> out = new LinkedHashMap<>(report.toMap());
        out.put("scope", (layerId != null && !layerId.isBlank()) ? "layer:" + layerId.trim() : "scene");
        out.put("terrain_aware", terrain != null);
        return out;
    }

    private List<String> collectQuickPreviewLintWarnings() {
        var display = service.scene().collectDisplayVoxels(true);
        Map<BlockCoord, String> merged = new LinkedHashMap<>(display.size());
        for (var e : display.entrySet()) {
            merged.put(e.getKey(), e.getValue().blockState());
        }
        java.util.function.Predicate<String> knownBlockCheck = service.worldReader() != null
                ? service.worldReader()::isKnownBlockId
                : null;
        return ArchitecturalLinter.quickPreviewWarnings(merged, knownBlockCheck, 12);
    }

    private static void appendWarnings(Map<String, Object> target, Map<String, Object> raw, List<String> extraWarnings) {
        if (extraWarnings == null || extraWarnings.isEmpty()) {
            return;
        }
        List<String> combined = new ArrayList<>();
        Object existingWarnings = raw.get("warnings");
        if (existingWarnings instanceof List<?> list) {
            for (Object w : list) {
                if (w != null) combined.add(w.toString());
            }
        }
        combined.addAll(extraWarnings);
        target.put("warnings", List.copyOf(combined));
    }

    private TerrainSnapshot trySampleTerrain() {
        if (service.worldReader() == null || !service.isWorldLoaded()) {
            return null;
        }
        try {
            return service.sampleActiveSiteTerrain();
        } catch (AedixException ex) {
            return null;
        }
    }

    private TerrainSnapshot trySampleTerrainAroundScene(int padXZ) {
        if (service.worldReader() == null || !service.isWorldLoaded()) {
            return null;
        }
        try {
            return service.sampleTerrainAroundScene(padXZ);
        } catch (AedixException ex) {
            return null;
        }
    }

    // ==================== Descriptions ====================

    private static Map<String, Object> describeWorld() {
        return Map.of(
                "domain", "world",
                "description", "Live Minecraft world perception and scene-origin anchoring.",
                "actions", List.of(
                        Map.of(
                                "action", "get_site_terrain",
                                "description", "Sample vegetation-filtered terrain elevation, semantic site analysis (natural vs man-made, flat patches, cliffs, overhangs, ASCII map), water mask, and surface material counts.",
                                "required", List.of(),
                                "optional", List.of("center ([x,y,z])", "anchor (origin|player|crosshair)", "radius (1..48, default 16)", "min_x", "max_x", "min_z", "max_z", "include_block_stats (default true)", "include_site_analysis (default true)", "include_raw_grid (default true)")
                        ),
                        Map.of(
                                "action", "scan_world_blocks",
                                "description", "Read actual 3D blocks in the live Minecraft world within a bounding box (min/max or center+radius). Supports surface_only filtering and lossless cuboids compression.",
                                "required", List.of(),
                                "optional", List.of("min ([x,y,z])", "max ([x,y,z])", "center ([x,y,z])", "radius_xz (0..24, default 8)", "radius_y (0..24, default 8)", "include_air (default false)", "include_states (default false)", "surface_only (default false)", "format (points|cuboids, default points)", "include_blocks", "exclude_blocks", "max_blocks (1..32768, default 8192)")
                        ),
                        Map.of(
                                "action", "set_scene_origin",
                                "description", "Set or move the world anchor origin [x, y, z] for local voxel coordinates (0, 0, 0).",
                                "required", List.of(),
                                "optional", List.of("origin ([x,y,z])", "use_player_target (boolean)", "use_player_feet (boolean)")
                        )
                )
        );
    }

    private static Map<String, Object> describeScene() {
        return Map.of(
                "domain", "scene",
                "description", "Transactional voxel scene staging, commits, undo/redo/clear, summary, and idempotency receipts.",
                "actions", List.of(
                        Map.of(
                                "action", "preview_voxel_ops",
                                "description", "Stage a batch of geometric operations (fill_box, hollow_box, set_block, clear_box) on a named layer with automatic connection fixing and quick lint warnings.",
                                "required", List.of("op_id", "layer_id", "ops"),
                                "optional", List.of("expected_revision", "replace_layer (default false)", "auto_connect (default true)", "include_world_neighbors (default false)", "update_world_neighbors (default matches include_world_neighbors)", "preserve_explicit_states (default true)")
                        ),
                        Map.of(
                                "action", "commit_preview",
                                "description", "Atomically commit a staged preview candidate into the voxel scene and push an undo snapshot.",
                                "required", List.of("op_id", "preview_id"),
                                "optional", List.of("expected_revision")
                        ),
                        Map.of(
                                "action", "discard_preview",
                                "description", "Discard a staged preview candidate without mutating the scene.",
                                "required", List.of("op_id", "preview_id"),
                                "optional", List.of()
                        ),
                        Map.of(
                                "action", "undo_scene",
                                "description", "Undo the latest committed scene change.",
                                "required", List.of("op_id"),
                                "optional", List.of("expected_revision")
                        ),
                        Map.of(
                                "action", "redo_scene",
                                "description", "Redo the most recently undone scene change.",
                                "required", List.of("op_id"),
                                "optional", List.of("expected_revision")
                        ),
                        Map.of(
                                "action", "clear_scene",
                                "description", "Clear all committed layers and pending previews (undoable).",
                                "required", List.of("op_id"),
                                "optional", List.of("expected_revision")
                        ),
                        Map.of(
                                "action", "get_scene_summary",
                                "description", "Read committed scene revision, layer counts, total voxels, palette counts, undo/redo depth, and pending previews.",
                                "required", List.of(),
                                "optional", List.of()
                        ),
                        Map.of(
                                "action", "get_op_receipt",
                                "description", "Look up the cached result of a previous side-effecting operation by op_id.",
                                "required", List.of("op_id"),
                                "optional", List.of()
                        )
                )
        );
    }

    private static Map<String, Object> describeIo() {
        return Map.of(
                "domain", "io",
                "description", "Import/export Litematica .litematic schematics and import existing live-world 3D regions into VoxelScene layers.",
                "actions", List.of(
                        Map.of(
                                "action", "import_litematic",
                                "description", "Import a standard .litematic schematic file from the schematics folder into a VoxelScene layer.",
                                "required", List.of("name"),
                                "optional", List.of("layer_id (default 'imported')", "offset ([dx,dy,dz])", "replace_layer (default true)", "auto_commit (default false)", "op_id", "expected_revision")
                        ),
                        Map.of(
                                "action", "export_litematic",
                                "description", "Export committed VoxelScene blocks as a standard .litematic file in the Minecraft schematics folder.",
                                "required", List.of("name"),
                                "optional", List.of("author (default 'Aedix')", "description", "tight_bounds (default true)")
                        ),
                        Map.of(
                                "action", "import_world_region",
                                "description", "Scan an existing 3D region of the live Minecraft world and import non-air blocks (with full block states) into a VoxelScene layer.",
                                "required", List.of(),
                                "optional", List.of("min ([x,y,z])", "max ([x,y,z])", "center ([x,y,z])", "radius_xz (0..24, default 8)", "radius_y (0..24, default 8)", "layer_id (default 'world_import')", "include_states (default true)", "include_blocks", "exclude_blocks", "rebase_origin (default true)", "replace_layer (default true)", "auto_commit (default false)", "op_id", "expected_revision")
                        )
                )
        );
    }

    private static Map<String, Object> describeScript() {
        return Map.of(
                "domain", "script",
                "description", "Sandboxed procedural building script engine with auto-connect, optional auto-commit, quick lint warnings, and built-in palette helpers.",
                "builtins", List.of(
                        "Site/Terrain: sizeX(), sizeY(), sizeZ(), groundY(lx, lz), worldGroundY(lx, lz), isWater(lx, lz), worldBlock(lx, ly, lz)",
                        "Terrain Adaptation: setOnGround(x,dy,z,block), foundation(x1,z1,x2,z2,topY,block[,style,spacing]), gradePad(x1,z1,x2,z2,targetY,blend,surface[,sub]), groundPath(pointsXZ,width,block[,edge])",
                        "Voxels: set(x,y,z,block), clear(x,y,z), get(x,y,z), fill(x1,y1,z1,x2,y2,z2,block), hollow(x1,y1,z1,x2,y2,z2,block), replaceBox(x1,y1,z1,x2,y2,z2,mask,toBlock[,chance])",
                        "Architecture/Curves: roof(x1,y,z1,x2,z2,style,stairBlock,solidBlock[,overhang,ridgeAxis]), ellipsoid(cx,cy,cz,rx,ry,rz,block[,hollow]), weather(x1,y1,z1,x2,y2,z2,baseBlock,variants[,scale,threshold]), line(...), cylinder(...), arch(...), bezier(...)",
                        "Palette/Math: paletteGradient(from,to[,steps,scope,tag]), paletteFamily(block,variant), palettePick(blocksArray,x,y,z), noise2d(x,z), range(a,b[,step]), floor/ceil/round/abs/min/max/clamp/sin/cos/sqrt/pow/len/log"
                ),
                "actions", List.of(
                        Map.of(
                                "action", "run_script",
                                "description", "Execute a sandboxed Aedix script and stage (or auto-commit) resulting blocks into a layer.",
                                "required", List.of("script", "op_id", "layer_id"),
                                "optional", List.of("expected_revision", "replace_layer (default true)", "dry_run (default false)", "auto_connect (default true)", "include_world_neighbors (default false)", "update_world_neighbors (default matches include_world_neighbors)", "preserve_explicit_states (default true)", "auto_commit (default false)", "include_lint (default true)", "max_steps", "timeout_ms")
                        )
                )
        );
    }

    private static Map<String, Object> describeGeometry() {
        return Map.of(
                "domain", "geometry",
                "description", "Layer-level and whole-scene geometric transforms and automatic Minecraft block-state connection fixing.",
                "actions", List.of(
                        Map.of(
                                "action", "transform_layer",
                                "description", "Translate, rotate_y (0/90/180/270), and/or mirror (none/x/z) a committed layer while updating directional block states. Stages a preview.",
                                "required", List.of("op_id", "layer_id"),
                                "optional", List.of("target_layer_id", "expected_revision", "rotate_y", "mirror", "translate ([dx,dy,dz])", "pivot ([x,y,z])")
                        ),
                        Map.of(
                                "action", "transform_scene",
                                "description", "Atomically rotate_y (0/90/180/270), mirror (none/x/z), and/or translate ALL committed layers around a shared bounding-box center pivot (single undoable step).",
                                "required", List.of(),
                                "optional", List.of("op_id", "expected_revision", "rotate_y", "mirror", "translate ([dx,dy,dz])", "pivot ([x,y,z])")
                        ),
                        Map.of(
                                "action", "auto_connect",
                                "description", "Fix stairs shapes (inner/outer corners), fences, walls, glass panes/iron bars, double-tall doors, and double chests in a committed layer. Optionally samples and bidirectionally updates adjacent live-world neighbors for local renovations. Stages a preview.",
                                "required", List.of("op_id", "layer_id"),
                                "optional", List.of("expected_revision", "include_world_neighbors (default false)", "update_world_neighbors (default matches include_world_neighbors)", "preserve_explicit_states (default false)")
                        )
                )
        );
    }

    private static Map<String, Object> describePalette() {
        return Map.of(
                "domain", "palette",
                "description", "OKLab perceptual gradients, exact block-family lookups, theme presets, and survival material bills.",
                "actions", List.of(
                        Map.of(
                                "action", "gradient",
                                "description", "Compute a perceptually smooth OKLab block gradient between two blocks.",
                                "required", List.of("from_block", "to_block"),
                                "optional", List.of("steps (2..12, default 5)", "scope (survival|all, default survival)", "tag (e.g. stone, wood, terracotta)")
                        ),
                        Map.of(
                                "action", "family",
                                "description", "Look up exact valid Minecraft sibling blocks (stairs, slab, wall, fence, door, trapdoor, log) for a material.",
                                "required", List.of("block"),
                                "optional", List.of()
                        ),
                        Map.of(
                                "action", "presets",
                                "description", "List built-in architectural theme palettes or fetch a specific preset by name.",
                                "required", List.of(),
                                "optional", List.of("name")
                        ),
                        Map.of(
                                "action", "bill",
                                "description", "Compute survival material counts, stack breakdowns, and shulker box totals for the committed scene or a single layer.",
                                "required", List.of(),
                                "optional", List.of("layer_id")
                        )
                )
        );
    }

    private static Map<String, Object> describeLint() {
        return Map.of(
                "domain", "lint",
                "description", "Headless architectural rule validator returning structured coordinates and fix suggestions.",
                "actions", List.of(
                        Map.of(
                                "action", "check_scene",
                                "description", "Check committed scene (or layer) for floating unsupported blocks, water foundations, doorway/stair headroom, interior reachability, half-slab floating gaps, diagonal pane corner gaps, multiblock pairing (chests/doors/beds), double-door hinge symmetry, terrain fit (suspended slope foundations & buried doorways), and live block ID validity.",
                                "required", List.of(),
                                "optional", List.of("layer_id", "rules (array of floating_support|headroom|reachability|half_slab_gap|pane_corner_gap|multiblock_pairing|block_id_validity|terrain_fit|double_door_hinge)", "max_issues (default 50)")
                        )
                )
        );
    }

    private static AedixException unknownAction(String domain, String action) {
        return new AedixException(ErrorCode.INVALID_ARGUMENT,
                "Unknown action '" + action + "' in domain '" + domain
                        + "'. Call domain_describe(domain='" + domain + "') to inspect valid actions.");
    }

    // ==================== Arg Helpers ====================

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

    private static String optString(JsonObject obj, String key, String fallback) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) return fallback;
        return el.getAsString();
    }

    private static Long optLong(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) return null;
        try {
            return el.getAsLong();
        } catch (Exception ex) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, key + " must be an integer");
        }
    }

    private static long optLongPrimitive(JsonObject obj, String key, long fallback) {
        Long v = optLong(obj, key);
        return v == null ? fallback : v;
    }

    private static int optInt(JsonObject obj, String key, int fallback) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) return fallback;
        try {
            return el.getAsInt();
        } catch (Exception ex) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, key + " must be an integer");
        }
    }

    private static Integer optIntegerObj(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) return null;
        try {
            return el.getAsInt();
        } catch (Exception ex) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, key + " must be an integer");
        }
    }

    private static boolean optBool(JsonObject obj, String key, boolean fallback) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) return fallback;
        return el.getAsBoolean();
    }

    private static BlockCoord optCoord(JsonObject obj, String key, BlockCoord fallback) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) return fallback;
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

    private static Set<String> parseStringSet(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) return Set.of();
        if (!el.isJsonArray()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, key + " must be an array of strings");
        }
        Set<String> out = new HashSet<>();
        for (JsonElement item : el.getAsJsonArray()) {
            if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
                out.add(item.getAsString().trim().toLowerCase(Locale.ROOT));
            }
        }
        return out;
    }

    private static Map<String, Object> regionToMap(RegionBox r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("min", List.of(r.min().x(), r.min().y(), r.min().z()));
        m.put("max", List.of(r.max().x(), r.max().y(), r.max().z()));
        m.put("size", List.of(r.sizeX(), r.sizeY(), r.sizeZ()));
        m.put("volume", r.volume());
        return m;
    }
}
