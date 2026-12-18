package io.github.oftx.aedix.mcp;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import io.github.oftx.aedix.core.AedixException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure-Java JSON-RPC 2.0 MCP protocol handler (Streamable HTTP compatible).
 */
public final class McpJsonRpcHandler {

    public static final String PROTOCOL_VERSION = "2025-03-26";
    public static final String SERVER_NAME = "aedix";
    public static final String SERVER_VERSION = "0.1.0";

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final McpToolRegistry registry;

    public McpJsonRpcHandler(McpToolRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    /**
     * Handles a single JSON-RPC payload. Returns {@code null} for JSON-RPC notifications (HTTP 202).
     */
    public String handle(String rawJson) {
        JsonObject req;
        try {
            JsonElement parsed = JsonParser.parseString(rawJson);
            if (!parsed.isJsonObject()) {
                return serializeError(null, -32600, "Invalid Request: expected JSON object");
            }
            req = parsed.getAsJsonObject();
        } catch (JsonSyntaxException ex) {
            return serializeError(null, -32700, "Parse error: " + ex.getMessage());
        }

        JsonElement id = req.get("id");
        boolean isNotification = (id == null || id.isJsonNull());
        String method = req.has("method") && req.get("method").isJsonPrimitive()
                ? req.get("method").getAsString()
                : null;
        if (method == null || method.isBlank()) {
            return serializeError(id, -32600, "Invalid Request: missing method");
        }

        JsonObject params = req.has("params") && req.get("params").isJsonObject()
                ? req.getAsJsonObject("params")
                : new JsonObject();

        if (isNotification && method.startsWith("notifications/")) {
            return null;
        }

        try {
            Object result = switch (method) {
                case "initialize" -> handleInitialize(params);
                case "ping" -> Map.of();
                case "tools/list" -> Map.of("tools", registry.listTools());
                case "tools/call" -> handleToolCall(params);
                case "resources/list" -> Map.of("resources", registry.listResources());
                case "resources/read" -> handleResourceRead(params);
                default -> throw new MethodNotFoundException("Method not found: " + method);
            };
            if (isNotification) {
                return null;
            }
            return serializeResult(id, result);
        } catch (MethodNotFoundException ex) {
            return serializeError(id, -32601, ex.getMessage());
        } catch (AedixException ex) {
            return serializeError(id, -32602, ex.code().name() + ": " + ex.getMessage());
        } catch (Exception ex) {
            return serializeError(id, -32603, "Internal error: " + ex.getMessage());
        }
    }

    private Map<String, Object> handleInitialize(JsonObject params) {
        String clientProtocol = params.has("protocolVersion") && params.get("protocolVersion").isJsonPrimitive()
                ? params.get("protocolVersion").getAsString()
                : PROTOCOL_VERSION;

        Map<String, Object> capabilities = new LinkedHashMap<>();
        capabilities.put("tools", Map.of("listChanged", false));
        capabilities.put("resources", Map.of("listChanged", false));
        capabilities.put("experimental", Map.of(
                "aedixWorkflow", Map.of("version", 1)
        ));

        Map<String, Object> serverInfo = new LinkedHashMap<>();
        serverInfo.put("name", SERVER_NAME);
        serverInfo.put("version", SERVER_VERSION);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("protocolVersion", clientProtocol);
        res.put("capabilities", capabilities);
        res.put("serverInfo", serverInfo);
        res.put("instructions", "Aedix Minecraft 26.3 client MCP server (7 top-level tools + 7 progressive domains). Start with get_session_status, discover and invoke capabilities via domain_describe and domain_call (domains: world, scene, io, script, geometry, palette, lint), inspect visually with capture_preview, and apply live-world changes with apply_to_world / fill_world_box / rollback_world_build.");
        return res;
    }

    private Map<String, Object> handleToolCall(JsonObject params) {
        if (!params.has("name") || !params.get("name").isJsonPrimitive()) {
            throw new AedixException(AedixException.ErrorCode.INVALID_ARGUMENT, "tools/call requires 'name'");
        }
        String name = params.get("name").getAsString();
        JsonObject arguments = params.has("arguments") && params.get("arguments").isJsonObject()
                ? params.getAsJsonObject("arguments")
                : new JsonObject();

        try {
            Map<String, Object> rawPayload = registry.callTool(name, arguments);
            Map<String, Object> payload = new LinkedHashMap<>(rawPayload);
            Object rawImages = payload.remove("_mcp_images");

            java.util.List<Map<String, Object>> content = new java.util.ArrayList<>();
            if (rawImages instanceof java.util.List<?> imageList) {
                for (Object item : imageList) {
                    if (item instanceof Map<?, ?> imgMap) {
                        Map<String, Object> block = new LinkedHashMap<>();
                        block.put("type", "image");
                        block.put("data", String.valueOf(imgMap.get("data")));
                        block.put("mimeType", String.valueOf(imgMap.get("mimeType")));
                        content.add(block);
                    }
                }
            }
            content.add(Map.of("type", "text", "text", GSON.toJson(payload)));

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("isError", false);
            res.put("content", content);
            res.put("structuredContent", payload);
            return res;
        } catch (AedixException ex) {
            Map<String, Object> errPayload = Map.of(
                    "code", ex.code().name(),
                    "message", ex.getMessage()
            );
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("isError", true);
            res.put("content", List.of(Map.of("type", "text", "text", GSON.toJson(errPayload))));
            res.put("structuredContent", errPayload);
            return res;
        }
    }

    private Map<String, Object> handleResourceRead(JsonObject params) {
        if (!params.has("uri") || !params.get("uri").isJsonPrimitive()) {
            throw new AedixException(AedixException.ErrorCode.INVALID_ARGUMENT, "resources/read requires 'uri'");
        }
        String uri = params.get("uri").getAsString();
        Map<String, Object> data = registry.readResource(uri);
        return Map.of("contents", List.of(Map.of(
                "uri", uri,
                "mimeType", "application/json",
                "text", GSON.toJson(data)
        )));
    }

    private static String serializeResult(JsonElement id, Object result) {
        JsonObject resp = new JsonObject();
        resp.addProperty("jsonrpc", "2.0");
        if (id != null) {
            resp.add("id", id);
        }
        resp.add("result", GSON.toJsonTree(result));
        return GSON.toJson(resp);
    }

    private static String serializeError(JsonElement id, int code, String message) {
        JsonObject err = new JsonObject();
        err.addProperty("code", code);
        err.addProperty("message", message);

        JsonObject resp = new JsonObject();
        resp.addProperty("jsonrpc", "2.0");
        if (id != null) {
            resp.add("id", id);
        } else {
            resp.add("id", null);
        }
        resp.add("error", err);
        return GSON.toJson(resp);
    }

    private static final class MethodNotFoundException extends RuntimeException {
        MethodNotFoundException(String message) {
            super(message);
        }
    }
}
