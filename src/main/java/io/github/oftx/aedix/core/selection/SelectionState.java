package io.github.oftx.aedix.core.selection;

import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;

import java.util.Optional;

/**
 * Immutable snapshot of the active site selection and optional write-lock scope.
 */
public record SelectionState(
        Optional<BlockCoord> pos1,
        Optional<BlockCoord> pos2,
        Optional<RegionBox> region,
        Optional<RegionBox> writeLock,
        long revision
) {
    public static SelectionState empty(long revision) {
        return new SelectionState(Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), revision);
    }

    public boolean hasCompleteRegion() {
        return region.isPresent();
    }

    public boolean isWritable(BlockCoord coord) {
        if (region.isEmpty() || !region.get().contains(coord)) {
            return false;
        }
        return writeLock.isEmpty() || writeLock.get().contains(coord);
    }
}
