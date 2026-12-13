package io.github.oftx.aedix.core.selection;

import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;

import java.util.Objects;
import java.util.Optional;
import java.util.function.IntSupplier;

/**
 * Thread-safe manager for the player's primary build selection and optional local write-lock.
 */
public final class SelectionManager {

    private final IntSupplier maxVolumeSupplier;

    private BlockCoord pos1;
    private BlockCoord pos2;
    private RegionBox region;
    private RegionBox writeLock;
    private long revision = 0;

    public SelectionManager(IntSupplier maxVolumeSupplier) {
        this.maxVolumeSupplier = Objects.requireNonNull(maxVolumeSupplier, "maxVolumeSupplier");
    }

    public synchronized SelectionState snapshot() {
        return new SelectionState(
                Optional.ofNullable(pos1),
                Optional.ofNullable(pos2),
                Optional.ofNullable(region),
                Optional.ofNullable(writeLock),
                revision
        );
    }

    public synchronized SelectionState setPos1(BlockCoord coord) {
        Objects.requireNonNull(coord, "coord");
        if (pos2 != null) {
            RegionBox candidate = RegionBox.fromCorners(coord, pos2);
            validateVolume(candidate);
            this.pos1 = coord;
            this.region = candidate;
            pruneInvalidWriteLock();
        } else {
            this.pos1 = coord;
            this.region = null;
            this.writeLock = null;
        }
        this.revision++;
        return snapshot();
    }

    public synchronized SelectionState setPos2(BlockCoord coord) {
        Objects.requireNonNull(coord, "coord");
        if (pos1 != null) {
            RegionBox candidate = RegionBox.fromCorners(pos1, coord);
            validateVolume(candidate);
            this.pos2 = coord;
            this.region = candidate;
            pruneInvalidWriteLock();
        } else {
            this.pos2 = coord;
            this.region = null;
            this.writeLock = null;
        }
        this.revision++;
        return snapshot();
    }

    public synchronized SelectionState setWriteLock(RegionBox lockBox) {
        Objects.requireNonNull(lockBox, "lockBox");
        if (region == null) {
            throw new IllegalStateException("Cannot set write-lock without a complete primary selection");
        }
        if (!region.contains(lockBox.min()) || !region.contains(lockBox.max())) {
            throw new IllegalArgumentException("Write-lock region must be fully inside the primary selection");
        }
        this.writeLock = lockBox;
        this.revision++;
        return snapshot();
    }

    public synchronized SelectionState lockFullSelection() {
        if (region == null) {
            throw new IllegalStateException("Cannot lock without a complete primary selection");
        }
        this.writeLock = region;
        this.revision++;
        return snapshot();
    }

    public synchronized SelectionState clearWriteLock() {
        if (this.writeLock != null) {
            this.writeLock = null;
            this.revision++;
        }
        return snapshot();
    }

    public synchronized SelectionState clearAll() {
        boolean changed = pos1 != null || pos2 != null || region != null || writeLock != null;
        this.pos1 = null;
        this.pos2 = null;
        this.region = null;
        this.writeLock = null;
        if (changed) {
            this.revision++;
        }
        return snapshot();
    }

    private void validateVolume(RegionBox candidate) {
        int maxVolume = maxVolumeSupplier.getAsInt();
        if (candidate.volume() > maxVolume) {
            throw new IllegalArgumentException(
                    "Selection volume " + candidate.volume() + " exceeds configured limit " + maxVolume);
        }
    }

    private void pruneInvalidWriteLock() {
        if (writeLock != null && (region == null
                || !region.contains(writeLock.min())
                || !region.contains(writeLock.max()))) {
            writeLock = null;
        }
    }
}
