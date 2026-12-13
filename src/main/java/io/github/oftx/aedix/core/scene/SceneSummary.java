package io.github.oftx.aedix.core.scene;

import java.util.List;
import java.util.Map;

/**
 * Read-only summary of the committed voxel scene.
 */
public record SceneSummary(
        long revision,
        List<String> layerIds,
        Map<String, Integer> layerBlockCounts,
        int totalVoxels,
        Map<String, Integer> paletteCounts,
        int undoDepth,
        int redoDepth,
        List<String> pendingPreviewIds
) {
}
