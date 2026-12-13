package io.github.oftx.aedix.core;

/**
 * Structured domain exception mapped directly to MCP tool error codes.
 */
public final class AedixException extends RuntimeException {

    public enum ErrorCode {
        NO_WORLD,
        NO_SELECTION,
        OUT_OF_BOUNDS,
        WRITE_LOCKED,
        STALE_REVISION,
        INVALID_BLOCK,
        INVALID_ARGUMENT,
        PREVIEW_NOT_FOUND,
        MAIN_THREAD_TIMEOUT,
        SCRIPT_ERROR,
        SCRIPT_LIMIT_EXCEEDED,
        INTERNAL_ERROR
    }

    private final ErrorCode code;

    public AedixException(ErrorCode code, String message) {
        super(message);
        this.code = code;
    }

    public AedixException(ErrorCode code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public ErrorCode code() {
        return code;
    }
}
