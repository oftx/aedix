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
import io.github.oftx.aedix.core.script.AedixScriptEngine;
import io.github.oftx.aedix.core.script.AedixScriptEngine.ScriptLimits;
import io.github.oftx.aedix.core.selection.SelectionState;
import io.github.oftx.aedix.core.terrain.TerrainSampler;
import io.github.oftx.aedix.core.terrain.TerrainSnapshot;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Progressive capability domain router behind {@code domain_describe} and {@code domain_call}.
 * Exposes four Phase 4 domains: {@code script}, {@code geometry}, {@code palette}, and {@code lint}.
 */
public final class DomainDispatcher {

    private final AedixService service;

    public DomainDispatcher(AedixService service) {
        this.service = Objects.requireNonNull(service, "service");
    }

    public Map<String, Object> describe(String domain) {
        if (domain == null || domain.isBlank()) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("domains", List.of(
                    Map.of(
                            "name", "script",
                            "summary", "Sandboxed procedural building script engine with loops, functions, curves, noise, and live terrain queries (groundY, isWater).",
                            "actions", List.of("run_script")
                    ),
                    Map.of(
                            "name", "geometry",
                            "summary", "Atomic layer and whole-scene transforms (translate, rotate_y, mirror with directional state updates) and automatic block-state connection fixing (stairs, fences, walls, panes, doors).",
                            "actions", List.of("transform_layer", "transform_scene", "auto_connect")
                    ),
                    Map.of(
                            "name", "palette",
                            "summary", "OKLab perceptual material gradients, exact Minecraft block-family lookups, architectural theme presets, and survival material bills with shulker-box totals.",
                            "actions", List.of("gradient", "family", "presets", "bill")
                    ),
                    Map.of(
                            "name", "lint",
                            "summary", "Headless architectural linter checking floating/unsupported blocks, water foundations, doorway/stair headroom, and interior walkability reachability.",
                            "actions", List.of("check_scene")
                    )
            ));
            out.put("usage", "Call domain_describe(domain) to inspect full action schemas, then domain_call(domain, action, arguments) to execute.");
            return out;
        }

        return switch (domain.trim().toLowerCase()) {
            case "script" -> describeScript();
            case "geometry" -> describeGeometry();
            case "palette" -> describePalette();
            case "lint" -> describeLint();
            default -> throw new AedixException(ErrorCode.INVALID_ARGUMENT,
                    "Unknown domain: " + domain + ". Available domains: script, geometry, palette, lint");
        };
    }

    public Map<String, Object> call(String domain, String action, JsonObject args) {
        if (domain == null || domain.isBlank()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "domain is required");
        }
        if (action == null || action.isBlank()) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, "action is required");
        }
        JsonObject safeArgs = args == null ? new JsonObject() : args;
        String d = domain.trim().toLowerCase();
        String a = action.trim().toLowerCase();

        return switch (d) {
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
                    "Unknown domain: " + domain + ". Available domains: script, geometry, palette, lint");
        };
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

        Map<String, Object> staged = new LinkedHashMap<>(service.scene().previewBlockMap(
                opId,
                expectedRevision,
                layerId,
                replaceLayer,
                blocksToStage,
                sel,
                origin,
                "script.run_script",
                List.of()
        ));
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

    private static Map<String, Object> describeScript() {
        return Map.of(
                "domain", "script",
                "description", "Sandboxed procedural building script engine. Output stages through preview -> commit just like preview_voxel_ops.",
                "builtins", List.of(
                        "Site/Terrain: sizeX(), sizeY(), sizeZ(), groundY(lx, lz), worldGroundY(lx, lz), isWater(lx, lz), worldBlock(lx, ly, lz)",
                        "Terrain Adaptation: setOnGround(x,dy,z,block), foundation(x1,z1,x2,z2,topY,block[,style,spacing]), gradePad(x1,z1,x2,z2,targetY,blend,surface[,sub]), groundPath(pointsXZ,width,block[,edge])",
                        "Voxels: set(x,y,z,block), clear(x,y,z), get(x,y,z), fill(x1,y1,z1,x2,y2,z2,block), hollow(x1,y1,z1,x2,y2,z2,block), replaceBox(x1,y1,z1,x2,y2,z2,mask,toBlock[,chance])",
                        "Architecture/Curves: roof(x1,y,z1,x2,z2,style,stairBlock,solidBlock[,overhang,ridgeAxis]), ellipsoid(cx,cy,cz,rx,ry,rz,block[,hollow]), weather(x1,y1,z1,x2,y2,z2,baseBlock,variants[,scale,threshold]), line(...), cylinder(...), arch(...), bezier(...)",
                        "Palette/Math: palettePick(blocksArray,x,y,z), noise2d(x,z), range(a,b[,step]), floor/ceil/round/abs/min/max/clamp/sin/cos/sqrt/pow/len/log"
                ),
                "actions", List.of(
                        Map.of(
                                "action", "run_script",
                                "description", "Execute a sandboxed Aedix script and stage resulting blocks into a layer preview.",
                                "required", List.of("script", "op_id", "layer_id"),
                                "optional", List.of("expected_revision", "replace_layer (default true)", "dry_run (default false)", "auto_connect (default true)", "include_world_neighbors (default false)", "update_world_neighbors (default matches include_world_neighbors)", "preserve_explicit_states (default true)", "max_steps", "timeout_ms")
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
                "Unknown action '" + action + "' in domain '" + domain + "'");
    }

    // ==================== Arg Helpers ====================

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

    private static boolean optBool(JsonObject obj, String key, boolean fallback) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) return fallback;
        return el.getAsBoolean();
    }

    private static BlockCoord optCoord(JsonObject obj, String key, BlockCoord fallback) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) return fallback;
        if (!el.isJsonArray() || el.getAsJsonArray().size() != 3) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, key + " must be a 3-element [x, y, z] integer array");
        }
        JsonArray a = el.getAsJsonArray();
        try {
            return new BlockCoord(a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt());
        } catch (Exception ex) {
            throw new AedixException(ErrorCode.INVALID_ARGUMENT, key + " must contain integers");
        }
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
                out.add(item.getAsString().trim().toLowerCase());
            }
        }
        return out;
    }
}
