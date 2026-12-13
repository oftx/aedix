package io.github.oftx.aedix.core.scene;

import java.util.Map;

/**
 * Idempotent receipt stored for side-effecting scene operations keyed by {@code opId}.
 */
public record OpReceipt(
        String opId,
        String action,
        long sceneRevision,
        Map<String, Object> result,
        long timestampMs
) {
}
