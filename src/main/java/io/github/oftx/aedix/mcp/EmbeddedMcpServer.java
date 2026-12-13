package io.github.oftx.aedix.mcp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.oftx.aedix.core.AedixService;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight embedded Streamable HTTP MCP Server built on JDK 25 {@link HttpServer}
 * and Virtual Threads (zero external HTTP dependencies).
 */
public final class EmbeddedMcpServer implements McpServerHost {

    private static final int MAX_REQUEST_BYTES = 2 * 1024 * 1024; // 2 MiB
    private static final SecureRandom RANDOM = new SecureRandom();

    private final AedixService service;
    private final McpJsonRpcHandler rpcHandler;
    private final String host;
    private final int configuredPort;

    private HttpServer server;
    private ExecutorService executor;
    private volatile int boundPort;
    private volatile String sessionToken;

    public EmbeddedMcpServer(AedixService service) {
        this(service, service.config().mcpHost(), service.config().mcpPort());
    }

    public EmbeddedMcpServer(AedixService service, String host, int port) {
        this.service = Objects.requireNonNull(service, "service");
        this.rpcHandler = new McpJsonRpcHandler(new McpToolRegistry(service));
        this.host = Objects.requireNonNull(host, "host");
        this.configuredPort = port;
    }

    @Override
    public synchronized void start() {
        if (server != null) {
            return;
        }
        try {
            HttpServer http = HttpServer.create(new InetSocketAddress(host, configuredPort), 0);
            ExecutorService exec = Executors.newVirtualThreadPerTaskExecutor();
            http.setExecutor(exec);
            http.createContext("/mcp", this::handleMcpExchange);
            http.start();
            this.server = http;
            this.executor = exec;
            this.boundPort = http.getAddress().getPort();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to bind Aedix MCP server on " + host + ":" + configuredPort, ex);
        }
    }

    @Override
    public synchronized void stop() {
        revokeSessionToken();
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        boundPort = 0;
    }

    @Override
    public synchronized boolean isRunning() {
        return server != null;
    }

    @Override
    public String endpointUrl() {
        int port = boundPort > 0 ? boundPort : configuredPort;
        return "http://" + host + ":" + port + "/mcp";
    }

    @Override
    public String issueSessionToken() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        String token = "aedix_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        this.sessionToken = token;
        return token;
    }

    @Override
    public void revokeSessionToken() {
        this.sessionToken = null;
    }

    @Override
    public boolean hasAuthToken() {
        String effective = activeToken();
        return effective != null && !effective.isEmpty();
    }

    private String activeToken() {
        if (sessionToken != null && !sessionToken.isBlank()) {
            return sessionToken;
        }
        if (!service.config().mcpRequireAuth()) {
            return null;
        }
        String cfgToken = service.config().authToken();
        return (cfgToken == null || cfgToken.isBlank()) ? null : cfgToken;
    }

    private void handleMcpExchange(HttpExchange exchange) throws IOException {
        try (exchange) {
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendText(exchange, 405, "text/plain; charset=utf-8", "Method Not Allowed: use POST /mcp");
                return;
            }

            String expectedToken = activeToken();
            if (expectedToken != null) {
                String auth = exchange.getRequestHeaders().getFirst("Authorization");
                if (auth == null || !auth.equals("Bearer " + expectedToken)) {
                    sendText(exchange, 401, "application/json; charset=utf-8",
                            "{\"error\":\"Unauthorized: missing or invalid Bearer token\"}");
                    return;
                }
            }

            byte[] bodyBytes = exchange.getRequestBody().readNBytes(MAX_REQUEST_BYTES + 1);
            if (bodyBytes.length > MAX_REQUEST_BYTES) {
                sendText(exchange, 413, "application/json; charset=utf-8",
                        "{\"error\":\"Payload Too Large\"}");
                return;
            }

            String body = new String(bodyBytes, StandardCharsets.UTF_8);
            String responseJson = rpcHandler.handle(body);
            if (responseJson == null) {
                exchange.sendResponseHeaders(202, -1);
                return;
            }
            sendText(exchange, 200, "application/json; charset=utf-8", responseJson);
        }
    }

    private static void sendText(HttpExchange exchange, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
