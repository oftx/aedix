package io.github.oftx.aedix.mcp;

import io.github.oftx.aedix.core.AedixService;
import io.github.oftx.aedix.core.config.AedixConfig;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmbeddedMcpServerTest {

    @Test
    void allowsNoTokenByDefaultAndEnforcesAuthOnlyWhenExplicitlyEnabled() throws Exception {
        AedixService service = new AedixService(AedixConfig.defaults());
        EmbeddedMcpServer server = new EmbeddedMcpServer(service, "127.0.0.1", 0);
        server.start();
        try {
            HttpClient client = HttpClient.newHttpClient();
            String payload = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}";

            // 1. Default mode: no token required -> 200 OK
            assertFalse(server.hasAuthToken());
            HttpRequest unauth = HttpRequest.newBuilder(URI.create(server.endpointUrl()))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();
            HttpResponse<String> rDefault = client.send(unauth, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, rDefault.statusCode());
            assertTrue(rDefault.body().contains("\"result\":{}"));

            // 2. Opt-in auth via session token: unauthenticated -> 401, valid Bearer -> 200
            String token = server.issueSessionToken();
            assertTrue(server.hasAuthToken());
            HttpResponse<String> r401 = client.send(unauth, HttpResponse.BodyHandlers.ofString());
            assertEquals(401, r401.statusCode());

            HttpRequest auth = HttpRequest.newBuilder(URI.create(server.endpointUrl()))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();
            HttpResponse<String> r200 = client.send(auth, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, r200.statusCode());
            assertTrue(r200.body().contains("\"result\":{}"));

            // 3. Revoking token restores open localhost (no token required)
            server.revokeSessionToken();
            assertFalse(server.hasAuthToken());
            HttpResponse<String> rOpenAgain = client.send(unauth, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, rOpenAgain.statusCode());
        } finally {
            server.stop();
        }
    }

    @Test
    void staticConfigTokenIsIgnoredUnlessMcpRequireAuthIsTrue() throws Exception {
        AedixConfig cfgDisabled = new AedixConfig(
                true, "127.0.0.1", 25575, false, "static-secret", 65_536, 10_000, true, 10
        );
        AedixService service = new AedixService(cfgDisabled);
        EmbeddedMcpServer server = new EmbeddedMcpServer(service, "127.0.0.1", 0);
        server.start();
        try {
            HttpClient client = HttpClient.newHttpClient();
            String payload = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}";
            HttpRequest unauth = HttpRequest.newBuilder(URI.create(server.endpointUrl()))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();

            // mcpRequireAuth=false -> ignores static authToken
            assertFalse(server.hasAuthToken());
            assertEquals(200, client.send(unauth, HttpResponse.BodyHandlers.ofString()).statusCode());

            // mcpRequireAuth=true -> enforces static authToken
            service.updateConfig(cfgDisabled.withMcpRequireAuth(true));
            assertTrue(server.hasAuthToken());
            assertEquals(401, client.send(unauth, HttpResponse.BodyHandlers.ofString()).statusCode());
        } finally {
            server.stop();
        }
    }
}
