package io.github.oftx.aedix.core.model;

import java.util.Objects;

/**
 * Axis-aligned inclusive 3D region defined by normalized min/max corners.
 */
public record RegionBox(BlockCoord min, BlockCoord max) {

    public RegionBox {
        Objects.requireNonNull(min, "min");
        Objects.requireNonNull(max, "max");
        if (min.x() > max.x() || min.y() > max.y() || min.z() > max.z()) {
            throw new IllegalArgumentException("min corner must be <= max corner on every axis");
        }
    }

    public static RegionBox fromCorners(BlockCoord first, BlockCoord second) {
        Objects.requireNonNull(first, "first");
        Objects.requireNonNull(second, "second");
        BlockCoord min = new BlockCoord(
                Math.min(first.x(), second.x()),
                Math.min(first.y(), second.y()),
                Math.min(first.z(), second.z())
        );
        BlockCoord max = new BlockCoord(
                Math.max(first.x(), second.x()),
                Math.max(first.y(), second.y()),
                Math.max(first.z(), second.z())
        );
        return new RegionBox(min, max);
    }

    public int sizeX() {
        return max.x() - min.x() + 1;
    }

    public int sizeY() {
        return max.y() - min.y() + 1;
    }

    public int sizeZ() {
        return max.z() - min.z() + 1;
    }

    public long volume() {
        return (long) sizeX() * sizeY() * sizeZ();
    }

    public boolean contains(BlockCoord coord) {
        Objects.requireNonNull(coord, "coord");
        return coord.x() >= min.x() && coord.x() <= max.x()
                && coord.y() >= min.y() && coord.y() <= max.y()
                && coord.z() >= min.z() && coord.z() <= max.z();
    }
}
