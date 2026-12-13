package io.github.oftx.aedix.core.hologram;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe runtime settings for the in-world Litematica-style hologram projection.
 */
public final class HologramSettings {

    public enum SliceMode {
        ALL,
        SINGLE_Y,
        BELOW_Y
    }

    private final AtomicLong version = new AtomicLong(1);
    private volatile boolean enabled = true;
    private volatile float alpha = 0.62f;
    private volatile SliceMode sliceMode = SliceMode.ALL;
    private volatile Integer sliceY = null;
    private volatile boolean diffOverlay = true;
    private volatile boolean showPendingPreviews = true;
    private volatile int maxRenderDistance = 96;

    public long version() {
        return version.get();
    }

    public boolean enabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        if (this.enabled != enabled) {
            this.enabled = enabled;
            version.incrementAndGet();
        }
    }

    public boolean toggle() {
        boolean next = !this.enabled;
        this.enabled = next;
        version.incrementAndGet();
        return next;
    }

    public float alpha() {
        return alpha;
    }

    public void setAlpha(float alpha) {
        float clamped = Math.max(0.10f, Math.min(1.0f, alpha));
        if (Float.compare(this.alpha, clamped) != 0) {
            this.alpha = clamped;
            version.incrementAndGet();
        }
    }

    public SliceMode sliceMode() {
        return sliceMode;
    }

    public Integer sliceY() {
        return sliceY;
    }

    public void setSliceAll() {
        if (this.sliceMode != SliceMode.ALL || this.sliceY != null) {
            this.sliceMode = SliceMode.ALL;
            this.sliceY = null;
            version.incrementAndGet();
        }
    }

    public void setSliceSingleY(int y) {
        this.sliceMode = SliceMode.SINGLE_Y;
        this.sliceY = y;
        version.incrementAndGet();
    }

    public void setSliceBelowY(int y) {
        this.sliceMode = SliceMode.BELOW_Y;
        this.sliceY = y;
        version.incrementAndGet();
    }

    public boolean diffOverlay() {
        return diffOverlay;
    }

    public void setDiffOverlay(boolean diffOverlay) {
        if (this.diffOverlay != diffOverlay) {
            this.diffOverlay = diffOverlay;
            version.incrementAndGet();
        }
    }

    public boolean showPendingPreviews() {
        return showPendingPreviews;
    }

    public void setShowPendingPreviews(boolean showPendingPreviews) {
        if (this.showPendingPreviews != showPendingPreviews) {
            this.showPendingPreviews = showPendingPreviews;
            version.incrementAndGet();
        }
    }

    public int maxRenderDistance() {
        return maxRenderDistance;
    }

    public void setMaxRenderDistance(int blocks) {
        int clamped = Math.max(16, Math.min(256, blocks));
        if (this.maxRenderDistance != clamped) {
            this.maxRenderDistance = clamped;
            version.incrementAndGet();
        }
    }

    public boolean acceptsWorldY(int worldY) {
        SliceMode mode = this.sliceMode;
        Integer y = this.sliceY;
        if (mode == SliceMode.ALL || y == null) {
            return true;
        }
        return switch (mode) {
            case SINGLE_Y -> worldY == y;
            case BELOW_Y -> worldY <= y;
            case ALL -> true;
        };
    }

    public boolean isAtSliceEdge(int worldY, int dy) {
        SliceMode mode = this.sliceMode;
        Integer y = this.sliceY;
        if (mode == SliceMode.ALL || y == null || dy == 0) {
            return false;
        }
        return switch (mode) {
            case SINGLE_Y -> worldY == y;
            case BELOW_Y -> dy > 0 && worldY == y;
            case ALL -> false;
        };
    }
}
