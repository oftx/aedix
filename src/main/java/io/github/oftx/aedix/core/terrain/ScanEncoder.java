package io.github.oftx.aedix.core.terrain;

import io.github.oftx.aedix.core.model.RegionBox;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Pluggable encoding strategies for {@link WorldBlockScanner}.
 * Supports legacy sparse point tuples ({@code [x, y, z, paletteIdx]}) and lossless greedy 3D cuboid
 * coalescing ({@code [x1, y1, z1, x2, y2, z2, paletteIdx]}) to dramatically reduce MCP token payloads.
 */
public final class ScanEncoder {

    public enum Format {
        POINTS,
        CUBOIDS;

        public static Format parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return POINTS;
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "cuboids", "boxes", "rle" -> CUBOIDS;
                case "points", "voxels" -> POINTS;
                default -> throw new IllegalArgumentException("Unsupported scan format: " + raw + " (use 'points' or 'cuboids')");
            };
        }
    }

    public record EncodedOutput(
            List<List<Integer>> entries,
            boolean truncated
    ) {}

    private ScanEncoder() {
    }

    /**
     * Losslessly merges contiguous same-palette voxels into maximal axis-aligned cuboids
     * {@code [wx1, wy1, wz1, wx2, wy2, wz2, paletteIdx]}.
     */
    public static EncodedOutput encodeCuboids(RegionBox region, int[] grid, int maxEntries) {
        int sx = region.sizeX();
        int sy = region.sizeY();
        int sz = region.sizeZ();
        int ox = region.min().x();
        int oy = region.min().y();
        int oz = region.min().z();

        boolean[] visited = new boolean[grid.length];
        List<List<Integer>> cuboids = new ArrayList<>();
        boolean truncated = false;

        for (int ly = 0; ly < sy; ly++) {
            for (int lz = 0; lz < sz; lz++) {
                for (int lx = 0; lx < sx; lx++) {
                    int idx = flatIndex(lx, ly, lz, sx, sz);
                    int pal = grid[idx];
                    if (pal < 0 || visited[idx]) {
                        continue;
                    }
                    if (cuboids.size() >= maxEntries) {
                        truncated = true;
                        return new EncodedOutput(cuboids, true);
                    }

                    // 1. Expand along +X
                    int x2 = lx;
                    while (x2 + 1 < sx) {
                        int nIdx = flatIndex(x2 + 1, ly, lz, sx, sz);
                        if (visited[nIdx] || grid[nIdx] != pal) {
                            break;
                        }
                        x2++;
                    }

                    // 2. Expand along +Z
                    int z2 = lz;
                    expandZ:
                    while (z2 + 1 < sz) {
                        for (int x = lx; x <= x2; x++) {
                            int nIdx = flatIndex(x, ly, z2 + 1, sx, sz);
                            if (visited[nIdx] || grid[nIdx] != pal) {
                                break expandZ;
                            }
                        }
                        z2++;
                    }

                    // 3. Expand along +Y
                    int y2 = ly;
                    expandY:
                    while (y2 + 1 < sy) {
                        for (int z = lz; z <= z2; z++) {
                            for (int x = lx; x <= x2; x++) {
                                int nIdx = flatIndex(x, y2 + 1, z, sx, sz);
                                if (visited[nIdx] || grid[nIdx] != pal) {
                                    break expandY;
                                }
                            }
                        }
                        y2++;
                    }

                    // Mark cuboid visited
                    for (int y = ly; y <= y2; y++) {
                        for (int z = lz; z <= z2; z++) {
                            int rowStart = flatIndex(lx, y, z, sx, sz);
                            Arrays.fill(visited, rowStart, rowStart + (x2 - lx + 1), true);
                        }
                    }

                    cuboids.add(List.of(ox + lx, oy + ly, oz + lz, ox + x2, oy + y2, oz + z2, pal));
                }
            }
        }
        return new EncodedOutput(cuboids, truncated);
    }

    public static int flatIndex(int lx, int ly, int lz, int sizeX, int sizeZ) {
        return (ly * sizeZ + lz) * sizeX + lx;
    }
}
