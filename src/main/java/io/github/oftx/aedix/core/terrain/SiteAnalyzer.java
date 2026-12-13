package io.github.oftx.aedix.core.terrain;

import io.github.oftx.aedix.core.model.RegionBox;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java semantic site analyzer operating on a {@link TerrainSnapshot}.
 * Extracts recommended floor elevation, man-made structure footprints, cliffs, overhangs,
 * flat buildable patches, and a compact ASCII map for token-efficient LLM perception.
 */
public final class SiteAnalyzer {

    public record FlatPatch(
            int minX, int minZ,
            int maxX, int maxZ,
            int widthX, int depthZ,
            int area,
            int elevationY
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("min_xz", List.of(minX, minZ));
            m.put("max_xz", List.of(maxX, maxZ));
            m.put("size_xz", List.of(widthX, depthZ));
            m.put("area", area);
            m.put("elevation_y", elevationY);
            return m;
        }
    }

    public record SiteAnalysis(
            Integer recommendedFloorY,
            int naturalDryColumns,
            int manMadeColumns,
            List<Integer> manMadeBboxXZ,
            int cliffColumns,
            int overhangColumns,
            List<FlatPatch> flatPatches,
            List<String> asciiMap,
            String asciiLegend
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("recommended_floor_y", recommendedFloorY);
            out.put("natural_dry_columns", naturalDryColumns);
            out.put("man_made_columns", manMadeColumns);
            out.put("man_made_bbox_xz", manMadeBboxXZ);
            out.put("cliff_columns", cliffColumns);
            out.put("overhang_columns", overhangColumns);
            List<Map<String, Object>> patches = new ArrayList<>(flatPatches.size());
            for (FlatPatch p : flatPatches) {
                patches.add(p.toMap());
            }
            out.put("flat_patches", patches);
            out.put("ascii_legend", asciiLegend);
            out.put("ascii_map", asciiMap);
            return out;
        }
    }

    private SiteAnalyzer() {
    }

    public static SiteAnalysis analyze(TerrainSnapshot snap) {
        RegionBox region = snap.region();
        int sizeX = region.sizeX();
        int sizeZ = region.sizeZ();
        int originX = region.min().x();
        int originZ = region.min().z();

        Map<Integer, Integer> naturalYFreq = new HashMap<>();
        boolean[][] manMade = new boolean[sizeX][sizeZ];
        boolean[][] cliff = new boolean[sizeX][sizeZ];
        boolean[][] overhang = new boolean[sizeX][sizeZ];

        int naturalDryCount = 0;
        int manMadeCount = 0;
        int overhangCount = 0;
        int mmMinX = Integer.MAX_VALUE, mmMinZ = Integer.MAX_VALUE;
        int mmMaxX = Integer.MIN_VALUE, mmMaxZ = Integer.MIN_VALUE;

        for (int lx = 0; lx < sizeX; lx++) {
            for (int lz = 0; lz < sizeZ; lz++) {
                int gy = snap.groundY(lx, lz);
                if (gy == TerrainSnapshot.NO_GROUND) {
                    continue;
                }
                if (snap.hasOverhangSpace(lx, lz)) {
                    overhang[lx][lz] = true;
                    overhangCount++;
                }
                String surf = snap.surfaceBlock(lx, lz);
                if (BlockClassifier.isManMade(surf)) {
                    manMade[lx][lz] = true;
                    manMadeCount++;
                    int wx = originX + lx;
                    int wz = originZ + lz;
                    mmMinX = Math.min(mmMinX, wx);
                    mmMaxX = Math.max(mmMaxX, wx);
                    mmMinZ = Math.min(mmMinZ, wz);
                    mmMaxZ = Math.max(mmMaxZ, wz);
                } else if (!snap.isWater(lx, lz)) {
                    naturalDryCount++;
                    naturalYFreq.merge(gy, 1, Integer::sum);
                }
            }
        }

        Integer recommendedFloorY = naturalYFreq.entrySet().stream()
                .max(Map.Entry.<Integer, Integer>comparingByValue()
                        .thenComparing(Map.Entry.comparingByKey(Comparator.reverseOrder())))
                .map(Map.Entry::getKey)
                .orElse(snap.groundColumns() == 0 ? null : snap.minGroundY());

        int cliffCount = 0;
        for (int lx = 0; lx < sizeX; lx++) {
            for (int lz = 0; lz < sizeZ; lz++) {
                int gy = snap.groundY(lx, lz);
                if (gy == TerrainSnapshot.NO_GROUND || manMade[lx][lz]) {
                    continue;
                }
                boolean isCliff = isCliffDelta(snap, manMade, gy, lx - 1, lz, sizeX, sizeZ)
                        || isCliffDelta(snap, manMade, gy, lx + 1, lz, sizeX, sizeZ)
                        || isCliffDelta(snap, manMade, gy, lx, lz - 1, sizeX, sizeZ)
                        || isCliffDelta(snap, manMade, gy, lx, lz + 1, sizeX, sizeZ);
                if (isCliff) {
                    cliff[lx][lz] = true;
                    cliffCount++;
                }
            }
        }

        List<FlatPatch> flatPatches = findTopFlatPatches(snap, manMade, originX, originZ, naturalYFreq, 3);
        List<String> asciiMap = renderAsciiMap(snap, manMade, cliff, overhang, recommendedFloorY);
        String legend = ".=flat(floorY) +=higher -=lower ^=cliff(>=2) ~=water #=man_made O=overhang ?=void (rows=Z north->south, cols=X west->east)";

        List<Integer> mmBbox = manMadeCount == 0 ? null : List.of(mmMinX, mmMinZ, mmMaxX, mmMaxZ);
        return new SiteAnalysis(
                recommendedFloorY,
                naturalDryCount,
                manMadeCount,
                mmBbox,
                cliffCount,
                overhangCount,
                flatPatches,
                asciiMap,
                legend
        );
    }

    private static boolean isCliffDelta(
            TerrainSnapshot snap, boolean[][] manMade, int gy,
            int nx, int nz, int sizeX, int sizeZ
    ) {
        if (nx < 0 || nx >= sizeX || nz < 0 || nz >= sizeZ || manMade[nx][nz]) {
            return false;
        }
        int ny = snap.groundY(nx, nz);
        return ny != TerrainSnapshot.NO_GROUND && Math.abs(gy - ny) >= 2;
    }

    private static List<FlatPatch> findTopFlatPatches(
            TerrainSnapshot snap,
            boolean[][] manMade,
            int originX,
            int originZ,
            Map<Integer, Integer> naturalYFreq,
            int maxPatches
    ) {
        int sizeX = snap.region().sizeX();
        int sizeZ = snap.region().sizeZ();

        // Evaluate top 4 most common natural elevations using largest-rectangle-in-histogram
        List<Integer> candidateYs = naturalYFreq.entrySet().stream()
                .sorted(Map.Entry.<Integer, Integer>comparingByValue(Comparator.reverseOrder()))
                .limit(4)
                .map(Map.Entry::getKey)
                .toList();

        List<FlatPatch> candidates = new ArrayList<>();
        for (int targetY : candidateYs) {
            int[] hist = new int[sizeX];
            FlatPatch best = null;
            for (int lz = 0; lz < sizeZ; lz++) {
                for (int lx = 0; lx < sizeX; lx++) {
                    int gy = snap.groundY(lx, lz);
                    boolean ok = gy == targetY && !snap.isWater(lx, lz) && !manMade[lx][lz];
                    hist[lx] = ok ? hist[lx] + 1 : 0;
                }
                FlatPatch rowBest = largestRectInRow(hist, lz, originX, originZ, targetY);
                if (rowBest != null && (best == null || rowBest.area() > best.area())) {
                    best = rowBest;
                }
            }
            if (best != null && best.widthX() >= 3 && best.depthZ() >= 3) {
                candidates.add(best);
            }
        }
        candidates.sort(Comparator.comparingInt(FlatPatch::area).reversed());
        return candidates.size() <= maxPatches ? candidates : candidates.subList(0, maxPatches);
    }

    private static FlatPatch largestRectInRow(int[] hist, int rowZ, int originX, int originZ, int targetY) {
        int n = hist.length;
        int[] stack = new int[n + 1];
        int top = -1;
        FlatPatch best = null;

        for (int i = 0; i <= n; i++) {
            int h = (i == n) ? 0 : hist[i];
            while (top >= 0 && hist[stack[top]] > h) {
                int height = hist[stack[top--]];
                int left = (top < 0) ? 0 : stack[top] + 1;
                int width = i - left;
                int area = width * height;
                if (width >= 3 && height >= 3 && (best == null || area > best.area())) {
                    int minX = originX + left;
                    int maxX = originX + i - 1;
                    int maxZ = originZ + rowZ;
                    int minZ = maxZ - height + 1;
                    best = new FlatPatch(minX, minZ, maxX, maxZ, width, height, area, targetY);
                }
            }
            stack[++top] = i;
        }
        return best;
    }

    private static List<String> renderAsciiMap(
            TerrainSnapshot snap,
            boolean[][] manMade,
            boolean[][] cliff,
            boolean[][] overhang,
            Integer floorY
    ) {
        int sizeX = snap.region().sizeX();
        int sizeZ = snap.region().sizeZ();
        int step = (Math.max(sizeX, sizeZ) > 48) ? 2 : 1;
        int refY = floorY == null ? 0 : floorY;

        List<String> rows = new ArrayList<>((sizeZ + step - 1) / step);
        for (int lz = 0; lz < sizeZ; lz += step) {
            StringBuilder row = new StringBuilder((sizeX + step - 1) / step);
            for (int lx = 0; lx < sizeX; lx += step) {
                int gy = snap.groundY(lx, lz);
                char ch;
                if (gy == TerrainSnapshot.NO_GROUND) {
                    ch = '?';
                } else if (manMade[lx][lz]) {
                    ch = '#';
                } else if (snap.isWater(lx, lz)) {
                    ch = '~';
                } else if (overhang[lx][lz]) {
                    ch = 'O';
                } else if (cliff[lx][lz]) {
                    ch = '^';
                } else if (floorY == null || gy == refY) {
                    ch = '.';
                } else if (gy > refY) {
                    ch = '+';
                } else {
                    ch = '-';
                }
                row.append(ch);
            }
            rows.add(row.toString());
        }
        return rows;
    }
}
