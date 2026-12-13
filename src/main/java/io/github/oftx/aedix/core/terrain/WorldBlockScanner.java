package io.github.oftx.aedix.core.terrain;

import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixException.ErrorCode;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.world.WorldReader;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pure-Java 3D world-block scanner that reads actual live Minecraft blocks across a {@link RegionBox}
 * through {@link WorldReader}, supporting optional exposed-surface filtering and pluggable encoding
 * ({@link ScanEncoder.Format#POINTS} or lossless {@link ScanEncoder.Format#CUBOIDS}).
 */
public final class WorldBlockScanner {

    public static final long MAX_SCAN_VOLUME = 65_536L;
    public static final int DEFAULT_MAX_BLOCKS = 8_192;
    public static final int HARD_MAX_BLOCKS = 32_768;

    public record ScanResult(
            String dimensionId,
            RegionBox region,
            long scannedVolume,
            boolean includeAir,
            boolean includeStates,
            boolean surfaceOnly,
            ScanEncoder.Format format,
            List<String> palette,
            Map<String, Integer> paletteCounts,
            List<List<Integer>> blocks,
            int totalMatchingBlocks,
            boolean truncated
    ) {
        /** Backward-compatible 10-arg constructor for legacy callers. */
        public ScanResult(
                String dimensionId,
                RegionBox region,
                long scannedVolume,
                boolean includeAir,
                boolean includeStates,
                List<String> palette,
                Map<String, Integer> paletteCounts,
                List<List<Integer>> blocks,
                int totalMatchingBlocks,
                boolean truncated
        ) {
            this(dimensionId, region, scannedVolume, includeAir, includeStates,
                    false, ScanEncoder.Format.POINTS, palette, paletteCounts, blocks, totalMatchingBlocks, truncated);
        }
    }

    private WorldBlockScanner() {
    }

    public static ScanResult scan(
            WorldReader reader,
            RegionBox requestedRegion,
            boolean includeAir,
            boolean includeStates,
            Set<String> includeBlocks,
            Set<String> excludeBlocks,
            int maxBlocks
    ) {
        return scan(reader, requestedRegion, includeAir, includeStates, includeBlocks, excludeBlocks,
                maxBlocks, false, ScanEncoder.Format.POINTS);
    }

    public static ScanResult scan(
            WorldReader reader,
            RegionBox requestedRegion,
            boolean includeAir,
            boolean includeStates,
            Set<String> includeBlocks,
            Set<String> excludeBlocks,
            int maxBlocks,
            boolean surfaceOnly,
            ScanEncoder.Format format
    ) {
        Objects.requireNonNull(reader, "reader");
        Objects.requireNonNull(requestedRegion, "requestedRegion");
        if (!reader.isWorldLoaded()) {
            throw new AedixException(ErrorCode.NO_WORLD, "No Minecraft world is currently loaded");
        }

        int clampedMinY = Math.max(requestedRegion.min().y(), reader.minBuildY());
        int clampedMaxY = Math.min(requestedRegion.max().y(), reader.maxBuildY());
        if (clampedMinY > clampedMaxY) {
            throw new AedixException(ErrorCode.OUT_OF_BOUNDS,
                    "Requested Y range [" + requestedRegion.min().y() + ".." + requestedRegion.max().y()
                            + "] is outside world build height [" + reader.minBuildY() + ".." + reader.maxBuildY() + "]");
        }

        RegionBox region = new RegionBox(
                new BlockCoord(requestedRegion.min().x(), clampedMinY, requestedRegion.min().z()),
                new BlockCoord(requestedRegion.max().x(), clampedMaxY, requestedRegion.max().z())
        );
        long volume = region.volume();
        if (volume > MAX_SCAN_VOLUME) {
            throw new AedixException(ErrorCode.OUT_OF_BOUNDS,
                    "Requested scan volume " + volume + " exceeds max 3D scan volume " + MAX_SCAN_VOLUME
                            + " (use smaller min/max or radius_xz/radius_y)");
        }

        int safeMaxBlocks = Math.max(1, Math.min(HARD_MAX_BLOCKS, maxBlocks <= 0 ? DEFAULT_MAX_BLOCKS : maxBlocks));
        ScanEncoder.Format safeFormat = format == null ? ScanEncoder.Format.POINTS : format;
        Set<String> includeSet = includeBlocks == null ? Set.of() : includeBlocks;
        Set<String> excludeSet = excludeBlocks == null ? Set.of() : excludeBlocks;

        int sx = region.sizeX();
        int sy = region.sizeY();
        int sz = region.sizeZ();
        int ox = region.min().x();
        int oy = region.min().y();
        int oz = region.min().z();

        // Pre-cache transparency grid when surfaceOnly is active to avoid redundant neighbor lookups
        boolean[] transparent = null;
        if (surfaceOnly) {
            transparent = new boolean[sx * sy * sz];
            for (int ly = 0; ly < sy; ly++) {
                for (int lz = 0; lz < sz; lz++) {
                    for (int lx = 0; lx < sx; lx++) {
                        String id = reader.getBlockId(new BlockCoord(ox + lx, oy + ly, oz + lz));
                        transparent[ScanEncoder.flatIndex(lx, ly, lz, sx, sz)] = BlockClassifier.isTransparentOrPassable(id);
                    }
                }
            }
        }

        List<String> palette = new ArrayList<>();
        Map<String, Integer> paletteIndex = new HashMap<>();
        Map<String, Integer> rawCounts = new HashMap<>();
        List<List<Integer>> pointEntries = safeFormat == ScanEncoder.Format.POINTS ? new ArrayList<>() : null;
        int[] cuboidGrid = null;
        if (safeFormat == ScanEncoder.Format.CUBOIDS) {
            cuboidGrid = new int[sx * sy * sz];
            Arrays.fill(cuboidGrid, -1);
        }

        int totalMatching = 0;
        boolean truncated = false;

        for (int ly = 0; ly < sy; ly++) {
            int wy = oy + ly;
            for (int lz = 0; lz < sz; lz++) {
                int wz = oz + lz;
                for (int lx = 0; lx < sx; lx++) {
                    int wx = ox + lx;
                    BlockCoord coord = new BlockCoord(wx, wy, wz);
                    String baseId = reader.getBlockId(coord);
                    if (!includeAir && BlockClassifier.isAir(baseId)) {
                        continue;
                    }
                    if (!includeSet.isEmpty() && !includeSet.contains(baseId)) {
                        continue;
                    }
                    if (!excludeSet.isEmpty() && excludeSet.contains(baseId)) {
                        continue;
                    }
                    if (surfaceOnly && !isExposed(reader, transparent, region, lx, ly, lz)) {
                        continue;
                    }

                    String entry = includeStates ? reader.getBlockStateString(coord) : baseId;
                    if (entry == null || entry.isBlank()) {
                        entry = baseId;
                    }

                    totalMatching++;
                    rawCounts.merge(entry, 1, Integer::sum);

                    if (safeFormat == ScanEncoder.Format.CUBOIDS) {
                        int idx = paletteIndex.computeIfAbsent(entry, k -> {
                            int next = palette.size();
                            palette.add(k);
                            return next;
                        });
                        cuboidGrid[ScanEncoder.flatIndex(lx, ly, lz, sx, sz)] = idx;
                    } else if (pointEntries.size() < safeMaxBlocks) {
                        int idx = paletteIndex.computeIfAbsent(entry, k -> {
                            int next = palette.size();
                            palette.add(k);
                            return next;
                        });
                        pointEntries.add(List.of(wx, wy, wz, idx));
                    } else {
                        truncated = true;
                    }
                }
            }
        }

        List<List<Integer>> encodedEntries;
        if (safeFormat == ScanEncoder.Format.CUBOIDS) {
            ScanEncoder.EncodedOutput encoded = ScanEncoder.encodeCuboids(region, cuboidGrid, safeMaxBlocks);
            encodedEntries = encoded.entries();
            truncated = encoded.truncated();
        } else {
            encodedEntries = pointEntries;
        }

        Map<String, Integer> sortedCounts = new LinkedHashMap<>();
        rawCounts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .forEach(e -> sortedCounts.put(e.getKey(), e.getValue()));

        return new ScanResult(
                reader.currentDimensionId(),
                region,
                volume,
                includeAir,
                includeStates,
                surfaceOnly,
                safeFormat,
                List.copyOf(palette),
                sortedCounts,
                encodedEntries,
                totalMatching,
                truncated
        );
    }

    private static boolean isExposed(
            WorldReader reader,
            boolean[] transparent,
            RegionBox region,
            int lx, int ly, int lz
    ) {
        return isNeighborTransparent(reader, transparent, region, lx + 1, ly, lz)
                || isNeighborTransparent(reader, transparent, region, lx - 1, ly, lz)
                || isNeighborTransparent(reader, transparent, region, lx, ly + 1, lz)
                || isNeighborTransparent(reader, transparent, region, lx, ly - 1, lz)
                || isNeighborTransparent(reader, transparent, region, lx, ly, lz + 1)
                || isNeighborTransparent(reader, transparent, region, lx, ly, lz - 1);
    }

    private static boolean isNeighborTransparent(
            WorldReader reader,
            boolean[] transparent,
            RegionBox region,
            int lx, int ly, int lz
    ) {
        int sx = region.sizeX();
        int sy = region.sizeY();
        int sz = region.sizeZ();
        if (lx >= 0 && lx < sx && ly >= 0 && ly < sy && lz >= 0 && lz < sz) {
            return transparent[ScanEncoder.flatIndex(lx, ly, lz, sx, sz)];
        }
        int wx = region.min().x() + lx;
        int wy = region.min().y() + ly;
        int wz = region.min().z() + lz;
        if (wy < reader.minBuildY() || wy > reader.maxBuildY()) {
            return true;
        }
        return BlockClassifier.isTransparentOrPassable(reader.getBlockId(new BlockCoord(wx, wy, wz)));
    }
}
