package io.github.oftx.aedix.core.build;

import io.github.oftx.aedix.core.build.FillVolumeCoalescer.BuildVolume;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.world.WorldBuilder.BlockPlacement;
import io.github.oftx.aedix.world.WorldReader;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * High-efficiency rollback planner for large builds.
 * <p>
 * Combines two major optimizations over naive per-block rollback:
 * <ol>
 *   <li><b>Live diff-skipping:</b> skips any recorded coordinate that already matches its original
 *       world state (e.g. after a partial, cancelled, or disconnected build) or sits in an unloaded chunk.</li>
 *   <li><b>Safe Octree Air-Wipe coalescing:</b> for blocks being restored to {@code minecraft:air},
 *       groups targets by 16x16x16 chunk section and recursively emits single large {@code /fill ... air}
 *       volumes whenever the bounding box contains zero protected (non-air) blocks—reducing tens of
 *       thousands of lacy leaf/branch rollback commands to a couple hundred lossless fills.</li>
 * </ol>
 * Air-wipe volumes are ordered top-down (preventing floating item drops), followed by non-air
 * terrain/structure restorations ordered bottom-up.
 */
public final class RollbackPlanner {

    public static final int DEFAULT_MAX_ROLLBACK_VOLUME = 4_096;

    private static final Comparator<BuildVolume> TOP_DOWN = Comparator
            .comparingInt((BuildVolume v) -> v.max().y()).reversed()
            .thenComparingInt(v -> v.min().z())
            .thenComparingInt(v -> v.min().x());

    public record RollbackPlan(
            List<BuildVolume> volumes,
            int blocksToRestore,
            int skippedMatching,
            int skippedUnloaded,
            int airWipeVolumes,
            int nonAirVolumes
    ) {}

    private record SectionKey(int sx, int sy, int sz) {}

    private RollbackPlanner() {
    }

    public static RollbackPlan plan(List<BlockPlacement> originalBlocks, WorldReader reader) {
        return plan(originalBlocks, reader, DEFAULT_MAX_ROLLBACK_VOLUME);
    }

    public static RollbackPlan plan(List<BlockPlacement> originalBlocks, WorldReader reader, int maxBoxVolume) {
        if (originalBlocks == null || originalBlocks.isEmpty()) {
            return new RollbackPlan(List.of(), 0, 0, 0, 0, 0);
        }
        int safeMaxVol = Math.max(1, Math.min(FillVolumeCoalescer.VANILLA_MAX_FILL_VOLUME, maxBoxVolume));

        // Deduplicate by coordinate (first recorded original wins if duplicates ever exist)
        Map<BlockCoord, String> dedup = new HashMap<>(originalBlocks.size() * 2);
        for (BlockPlacement p : originalBlocks) {
            dedup.putIfAbsent(p.worldPos(), p.blockState());
        }

        List<BlockCoord> airTargets = new ArrayList<>();
        Set<BlockCoord> airTargetSet = new HashSet<>();
        List<BlockPlacement> nonAirRestores = new ArrayList<>();
        Set<BlockCoord> nonAirRestoreCoords = new HashSet<>();
        int skippedMatching = 0;
        int skippedUnloaded = 0;

        for (Map.Entry<BlockCoord, String> entry : dedup.entrySet()) {
            BlockCoord pos = entry.getKey();
            String origState = entry.getValue();

            if (!reader.isChunkLoaded(pos)) {
                skippedUnloaded++;
                continue;
            }
            if (reader.matchesBlockState(pos, origState)) {
                skippedMatching++;
                continue;
            }
            if (BlockStateMatcher.isAirState(origState)) {
                airTargets.add(pos);
                airTargetSet.add(pos);
            } else {
                nonAirRestores.add(new BlockPlacement(pos, origState));
                nonAirRestoreCoords.add(pos);
            }
        }

        int blocksToRestore = airTargets.size() + nonAirRestores.size();
        if (blocksToRestore == 0) {
            return new RollbackPlan(List.of(), 0, skippedMatching, skippedUnloaded, 0, 0);
        }

        // 1. Safe Octree Air-Wipe coalescing per 16x16x16 section
        List<BuildVolume> airVolumes = new ArrayList<>();
        List<BlockPlacement> fallbackAir = new ArrayList<>();

        if (!airTargets.isEmpty()) {
            Map<SectionKey, List<BlockCoord>> bySection = new HashMap<>();
            for (BlockCoord c : airTargets) {
                SectionKey sk = new SectionKey(c.x() >> 4, c.y() >> 4, c.z() >> 4);
                bySection.computeIfAbsent(sk, k -> new ArrayList<>()).add(c);
            }
            for (List<BlockCoord> sectionPts : bySection.values()) {
                subdivideAirWipe(sectionPts, airTargetSet, nonAirRestoreCoords, reader, safeMaxVol, airVolumes, fallbackAir);
            }
            if (!fallbackAir.isEmpty()) {
                airVolumes.addAll(FillVolumeCoalescer.coalesce(fallbackAir, safeMaxVol));
            }
            airVolumes.sort(TOP_DOWN);
        }

        // 2. Non-air original blocks coalesced losslessly bottom-up
        List<BuildVolume> nonAirVolumes = nonAirRestores.isEmpty()
                ? List.of()
                : FillVolumeCoalescer.coalesce(nonAirRestores, safeMaxVol);

        List<BuildVolume> combined = new ArrayList<>(airVolumes.size() + nonAirVolumes.size());
        combined.addAll(airVolumes);
        combined.addAll(nonAirVolumes);

        return new RollbackPlan(
                List.copyOf(combined),
                blocksToRestore,
                skippedMatching,
                skippedUnloaded,
                airVolumes.size(),
                nonAirVolumes.size()
        );
    }

    private static void subdivideAirWipe(
            List<BlockCoord> pts,
            Set<BlockCoord> airTargetSet,
            Set<BlockCoord> nonAirRestoreCoords,
            WorldReader reader,
            int maxBoxVolume,
            List<BuildVolume> outVolumes,
            List<BlockPlacement> fallbackAir
    ) {
        if (pts.isEmpty()) {
            return;
        }
        if (pts.size() <= 3) {
            for (BlockCoord c : pts) {
                fallbackAir.add(new BlockPlacement(c, "minecraft:air"));
            }
            return;
        }

        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (BlockCoord c : pts) {
            if (c.x() < minX) minX = c.x();
            if (c.y() < minY) minY = c.y();
            if (c.z() < minZ) minZ = c.z();
            if (c.x() > maxX) maxX = c.x();
            if (c.y() > maxY) maxY = c.y();
            if (c.z() > maxZ) maxZ = c.z();
        }

        int sizeX = maxX - minX + 1;
        int sizeY = maxY - minY + 1;
        int sizeZ = maxZ - minZ + 1;
        long vol = (long) sizeX * (long) sizeY * (long) sizeZ;

        if (vol <= maxBoxVolume && isSafeToAirWipe(minX, minY, minZ, maxX, maxY, maxZ, airTargetSet, nonAirRestoreCoords, reader)) {
            outVolumes.add(new BuildVolume(
                    new BlockCoord(minX, minY, minZ),
                    new BlockCoord(maxX, maxY, maxZ),
                    "minecraft:air"
            ));
            return;
        }

        // Cannot wipe whole box safely; if box is tiny, hand off to exact coalescer
        int maxSpan = Math.max(sizeX, Math.max(sizeY, sizeZ));
        if (maxSpan <= 2 || pts.size() <= 4) {
            for (BlockCoord c : pts) {
                fallbackAir.add(new BlockPlacement(c, "minecraft:air"));
            }
            return;
        }

        // Split along longest axis at midpoint
        List<BlockCoord> left = new ArrayList<>(pts.size() / 2 + 1);
        List<BlockCoord> right = new ArrayList<>(pts.size() / 2 + 1);
        if (sizeX >= sizeY && sizeX >= sizeZ) {
            int mid = minX + (sizeX / 2) - 1;
            for (BlockCoord c : pts) {
                if (c.x() <= mid) left.add(c); else right.add(c);
            }
        } else if (sizeY >= sizeX && sizeY >= sizeZ) {
            int mid = minY + (sizeY / 2) - 1;
            for (BlockCoord c : pts) {
                if (c.y() <= mid) left.add(c); else right.add(c);
            }
        } else {
            int mid = minZ + (sizeZ / 2) - 1;
            for (BlockCoord c : pts) {
                if (c.z() <= mid) left.add(c); else right.add(c);
            }
        }

        if (left.isEmpty() || right.isEmpty()) {
            for (BlockCoord c : pts) {
                fallbackAir.add(new BlockPlacement(c, "minecraft:air"));
            }
            return;
        }

        subdivideAirWipe(left, airTargetSet, nonAirRestoreCoords, reader, maxBoxVolume, outVolumes, fallbackAir);
        subdivideAirWipe(right, airTargetSet, nonAirRestoreCoords, reader, maxBoxVolume, outVolumes, fallbackAir);
    }

    private static boolean isSafeToAirWipe(
            int minX, int minY, int minZ,
            int maxX, int maxY, int maxZ,
            Set<BlockCoord> airTargetSet,
            Set<BlockCoord> nonAirRestoreCoords,
            WorldReader reader
    ) {
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    BlockCoord c = new BlockCoord(x, y, z);
                    if (airTargetSet.contains(c)) {
                        continue;
                    }
                    if (nonAirRestoreCoords.contains(c)) {
                        return false;
                    }
                    if (!reader.isChunkLoaded(c)) {
                        return false;
                    }
                    if (!reader.matchesBlockState(c, "minecraft:air")) {
                        return false;
                    }
                }
            }
        }
        return true;
    }
}
