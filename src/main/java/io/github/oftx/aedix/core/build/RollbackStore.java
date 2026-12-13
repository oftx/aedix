package io.github.oftx.aedix.core.build;

import io.github.oftx.aedix.world.WorldBuilder.BlockPlacement;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;

/**
 * Bounded in-memory store of pre-build world snapshots for one-click rollback.
 */
public final class RollbackStore {

    private static final int MAX_SNAPSHOTS = 10;

    public record RollbackSnapshot(
            String snapshotId,
            String dimensionId,
            long timestampMs,
            List<BlockPlacement> originalBlocks
    ) {}

    private final Deque<RollbackSnapshot> snapshots = new ArrayDeque<>();
    private long sequence = 0;

    public synchronized RollbackSnapshot record(String dimensionId, List<BlockPlacement> originalBlocks) {
        String id = "rb-" + (++sequence);
        RollbackSnapshot snap = new RollbackSnapshot(
                id,
                dimensionId == null ? "" : dimensionId,
                System.currentTimeMillis(),
                List.copyOf(originalBlocks)
        );
        snapshots.push(snap);
        while (snapshots.size() > MAX_SNAPSHOTS) {
            snapshots.removeLast();
        }
        return snap;
    }

    public synchronized Optional<RollbackSnapshot> latest() {
        return Optional.ofNullable(snapshots.peek());
    }

    public synchronized Optional<RollbackSnapshot> find(String snapshotId) {
        if (snapshotId == null || snapshotId.isBlank()) {
            return latest();
        }
        String clean = snapshotId.trim();
        for (RollbackSnapshot snap : snapshots) {
            if (snap.snapshotId().equals(clean)) {
                return Optional.of(snap);
            }
        }
        return Optional.empty();
    }

    public synchronized int size() {
        return snapshots.size();
    }

    public synchronized void clear() {
        snapshots.clear();
    }
}
