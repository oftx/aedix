package io.github.oftx.aedix.core.build;

import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.world.WorldBuilder.BlockPlacement;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Clean-room 3-pass greedy 3D cuboid coalescer inspired by Litematica's chunk fill-volume algorithm.
 * <p>
 * Merges individual {@link BlockPlacement} entries with identical block states into axis-aligned
 * 3D cuboids in three deterministic passes:
 * <ol>
 *   <li>Merge contiguous {@code +X} runs into 1D strips</li>
 *   <li>Merge adjacent {@code +Z} strips of identical {@code (x, lenX, state)} into 2D XZ rectangles</li>
 *   <li>Merge adjacent {@code +Y} rectangles of identical {@code (x, z, lenX, lenZ, state)} into 3D cuboids</li>
 * </ol>
 * Cuboids exceeding {@code maxBoxVolume} (vanilla {@code /fill} limit: 32,768) are split cleanly along Y/Z.
 */
public final class FillVolumeCoalescer {

    public static final int VANILLA_MAX_FILL_VOLUME = 32_768;

    private static final Comparator<BlockCoord> YZX_ORDER = Comparator
            .comparingInt(BlockCoord::y)
            .thenComparingInt(BlockCoord::z)
            .thenComparingInt(BlockCoord::x);

    private static final Comparator<BuildVolume> VOLUME_BOTTOM_UP = Comparator
            .comparingInt((BuildVolume v) -> v.min().y())
            .thenComparingInt(v -> v.min().z())
            .thenComparingInt(v -> v.min().x());

    public record BuildVolume(BlockCoord min, BlockCoord max, String blockState) {
        public BuildVolume {
            Objects.requireNonNull(min, "min");
            Objects.requireNonNull(max, "max");
            Objects.requireNonNull(blockState, "blockState");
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

        public int blockCount() {
            return sizeX() * sizeY() * sizeZ();
        }

        public boolean isSingleBlock() {
            return min.equals(max);
        }

        public String toVanillaCommand() {
            return toVanillaCommand(true);
        }

        public String toVanillaCommand(boolean strict) {
            String suffix = strict ? " strict" : "";
            if (isSingleBlock()) {
                return "setblock "
                        + min.x() + " " + min.y() + " " + min.z() + " "
                        + blockState + suffix;
            }
            return "fill "
                    + min.x() + " " + min.y() + " " + min.z() + " "
                    + max.x() + " " + max.y() + " " + max.z() + " "
                    + blockState + suffix;
        }
    }

    private record StripKey(int y, int x, int lenX, String state) {}

    private record RectKey(int x, int z, int lenX, int lenZ, String state) {}

    private FillVolumeCoalescer() {
    }

    public static List<BuildVolume> coalesce(List<BlockPlacement> placements) {
        return coalesce(placements, VANILLA_MAX_FILL_VOLUME);
    }

    public static List<BuildVolume> coalesce(List<BlockPlacement> placements, int maxBoxVolume) {
        if (placements == null || placements.isEmpty()) {
            return List.of();
        }
        int safeMaxVol = Math.max(1, maxBoxVolume);

        // Deduplicate by coordinate (last wins) and sort in Y -> Z -> X order
        Map<BlockCoord, String> blockMap = new HashMap<>(placements.size() * 2);
        for (BlockPlacement p : placements) {
            blockMap.put(p.worldPos(), p.blockState());
        }
        List<BlockCoord> sortedCoords = new ArrayList<>(blockMap.keySet());
        sortedCoords.sort(YZX_ORDER);

        // Pass 1: Merge contiguous +X strips
        Set<BlockCoord> visited = new HashSet<>(sortedCoords.size() * 2);
        Map<StripKey, List<Integer>> stripsByKey = new LinkedHashMap<>();

        for (BlockCoord start : sortedCoords) {
            if (!visited.add(start)) {
                continue;
            }
            String state = blockMap.get(start);
            int lenX = 1;
            while (true) {
                BlockCoord next = new BlockCoord(start.x() + lenX, start.y(), start.z());
                if (state.equals(blockMap.get(next)) && visited.add(next)) {
                    lenX++;
                } else {
                    break;
                }
            }
            StripKey key = new StripKey(start.y(), start.x(), lenX, state);
            stripsByKey.computeIfAbsent(key, k -> new ArrayList<>()).add(start.z());
        }

        // Pass 2: Merge adjacent +Z strips with identical (y, x, lenX, state) into 2D XZ rectangles
        Map<RectKey, List<Integer>> rectsByKey = new LinkedHashMap<>();

        for (Map.Entry<StripKey, List<Integer>> entry : stripsByKey.entrySet()) {
            StripKey sk = entry.getKey();
            List<Integer> zList = entry.getValue();
            zList.sort(Integer::compareTo);

            int i = 0;
            while (i < zList.size()) {
                int zStart = zList.get(i);
                int lenZ = 1;
                while (i + lenZ < zList.size() && zList.get(i + lenZ) == zStart + lenZ) {
                    lenZ++;
                }
                RectKey rk = new RectKey(sk.x(), zStart, sk.lenX(), lenZ, sk.state());
                rectsByKey.computeIfAbsent(rk, k -> new ArrayList<>()).add(sk.y());
                i += lenZ;
            }
        }

        // Pass 3: Merge adjacent +Y rectangles with identical (x, z, lenX, lenZ, state) into 3D cuboids
        List<BuildVolume> volumes = new ArrayList<>();

        for (Map.Entry<RectKey, List<Integer>> entry : rectsByKey.entrySet()) {
            RectKey rk = entry.getKey();
            List<Integer> yList = entry.getValue();
            yList.sort(Integer::compareTo);

            int i = 0;
            while (i < yList.size()) {
                int yStart = yList.get(i);
                int lenY = 1;
                while (i + lenY < yList.size() && yList.get(i + lenY) == yStart + lenY) {
                    lenY++;
                }
                emitSplitVolumes(
                        rk.x(), yStart, rk.z(),
                        rk.x() + rk.lenX() - 1, yStart + lenY - 1, rk.z() + rk.lenZ() - 1,
                        rk.state(), safeMaxVol, volumes
                );
                i += lenY;
            }
        }

        volumes.sort(VOLUME_BOTTOM_UP);
        return List.copyOf(volumes);
    }

    /**
     * Directly partitions a solid axis-aligned {@link RegionBox} into compact 3D {@link BuildVolume}
     * sub-boxes (each {@code <= maxBoxVolume}, clamped to vanilla {@code /fill} limit 32,768) without
     * enumerating individual blocks or performing world diffing.
     *
     * @param box          inclusive world bounding box to fill
     * @param blockState   target namespaced block state (e.g. {@code minecraft:air})
     * @param maxBoxVolume maximum blocks per command ({@code 1..32768})
     * @param topDown      if {@code true}, emits higher Y bands first (ideal for clearing with air so
     *                     gravity/attached blocks disappear cleanly); otherwise emits bottom-up
     */
    public static List<BuildVolume> splitBox(RegionBox box, String blockState, int maxBoxVolume, boolean topDown) {
        Objects.requireNonNull(box, "box");
        Objects.requireNonNull(blockState, "blockState");
        int cap = Math.max(1, Math.min(VANILLA_MAX_FILL_VOLUME, maxBoxVolume));

        int sizeX = box.sizeX();
        int sizeY = box.sizeY();
        int sizeZ = box.sizeZ();
        if (box.volume() <= cap) {
            return List.of(new BuildVolume(box.min(), box.max(), blockState));
        }

        // Choose compact XZ-friendly chunk steps whose product stays <= cap
        int cubeSide = Math.max(1, (int) Math.floor(Math.cbrt(cap)));
        int stepX = Math.min(sizeX, cubeSide);
        int stepZ = Math.min(sizeZ, Math.max(1, Math.min(cubeSide, cap / stepX)));
        int stepY = Math.min(sizeY, Math.max(1, cap / (stepX * stepZ)));

        // Expand steps along any remaining dimension when the box is thin on other axes
        stepX = Math.min(sizeX, Math.max(stepX, cap / (stepY * stepZ)));
        stepZ = Math.min(sizeZ, Math.max(stepZ, cap / (stepX * stepY)));
        stepY = Math.min(sizeY, Math.max(stepY, cap / (stepX * stepZ)));

        int countX = (sizeX + stepX - 1) / stepX;
        int countY = (sizeY + stepY - 1) / stepY;
        int countZ = (sizeZ + stepZ - 1) / stepZ;
        List<BuildVolume> out = new ArrayList<>(Math.min(countX * countY * countZ, 16_384));

        int minX = box.min().x();
        int maxX = box.max().x();
        int minY = box.min().y();
        int maxY = box.max().y();
        int minZ = box.min().z();
        int maxZ = box.max().z();

        if (topDown) {
            for (int yHi = maxY; yHi >= minY; yHi -= stepY) {
                int yLo = Math.max(minY, yHi - stepY + 1);
                for (int z = minZ; z <= maxZ; z += stepZ) {
                    int zEnd = Math.min(maxZ, z + stepZ - 1);
                    for (int x = minX; x <= maxX; x += stepX) {
                        int xEnd = Math.min(maxX, x + stepX - 1);
                        out.add(new BuildVolume(
                                new BlockCoord(x, yLo, z),
                                new BlockCoord(xEnd, yHi, zEnd),
                                blockState
                        ));
                    }
                }
            }
        } else {
            for (int yLo = minY; yLo <= maxY; yLo += stepY) {
                int yHi = Math.min(maxY, yLo + stepY - 1);
                for (int z = minZ; z <= maxZ; z += stepZ) {
                    int zEnd = Math.min(maxZ, z + stepZ - 1);
                    for (int x = minX; x <= maxX; x += stepX) {
                        int xEnd = Math.min(maxX, x + stepX - 1);
                        out.add(new BuildVolume(
                                new BlockCoord(x, yLo, z),
                                new BlockCoord(xEnd, yHi, zEnd),
                                blockState
                        ));
                    }
                }
            }
        }
        return List.copyOf(out);
    }

    private static void emitSplitVolumes(
            int minX, int minY, int minZ,
            int maxX, int maxY, int maxZ,
            String state,
            int maxBoxVolume,
            List<BuildVolume> out
    ) {
        int sizeX = maxX - minX + 1;
        int sizeY = maxY - minY + 1;
        int sizeZ = maxZ - minZ + 1;
        long totalVol = (long) sizeX * (long) sizeY * (long) sizeZ;
        if (totalVol <= maxBoxVolume) {
            out.add(new BuildVolume(new BlockCoord(minX, minY, minZ), new BlockCoord(maxX, maxY, maxZ), state));
            return;
        }

        long layerVol = (long) sizeX * (long) sizeZ;
        if (layerVol <= maxBoxVolume) {
            int sliceH = (int) Math.max(1L, maxBoxVolume / layerVol);
            for (int y = minY; y <= maxY; y += sliceH) {
                int yEnd = Math.min(y + sliceH - 1, maxY);
                out.add(new BuildVolume(new BlockCoord(minX, y, minZ), new BlockCoord(maxX, yEnd, maxZ), state));
            }
            return;
        }

        // Single XZ layer exceeds maxBoxVolume: split along Z then Y
        int sliceZ = Math.max(1, maxBoxVolume / Math.max(1, sizeX));
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z += sliceZ) {
                int zEnd = Math.min(z + sliceZ - 1, maxZ);
                if ((long) sizeX * (zEnd - z + 1) <= maxBoxVolume) {
                    out.add(new BuildVolume(new BlockCoord(minX, y, z), new BlockCoord(maxX, y, zEnd), state));
                } else {
                    for (int x = minX; x <= maxX; x += maxBoxVolume) {
                        int xEnd = Math.min(x + maxBoxVolume - 1, maxX);
                        out.add(new BuildVolume(new BlockCoord(x, y, z), new BlockCoord(xEnd, y, zEnd), state));
                    }
                }
            }
        }
    }
}
