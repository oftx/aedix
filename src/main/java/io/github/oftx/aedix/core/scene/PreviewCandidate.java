package io.github.oftx.aedix.core.scene;

import io.github.oftx.aedix.core.model.BlockCoord;

import java.util.List;
import java.util.Map;

/**
 * Staged transactional edit waiting for explicit commit or discard.
 */
public record PreviewCandidate(
        String previewId,
        String opId,
        long baseRevision,
        String layerId,
        boolean replaceLayer,
        Map<BlockCoord, String> proposedLayerBlocks,
        int blocksChanged,
        List<String> warnings
) {
}
