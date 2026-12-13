package io.github.oftx.aedix.mcp;

/**
 * Lifecycle boundary for the embedded MCP Server.
 */
public interface McpServerHost {

    void start();

    void stop();

    boolean isRunning();

    String endpointUrl();

    String issueSessionToken();

    void revokeSessionToken();

    boolean hasAuthToken();
}
