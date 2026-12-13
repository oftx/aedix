package io.github.oftx.aedix.core.lint;

import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.core.terrain.TerrainSnapshot;

import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.function.Predicate;

/**
 * Pluggable architectural lint rule interface.
 * New lint checks implement this interface as small focused classes rather than growing
 * {@link ArchitecturalLinter}.
 */
public interface LintRule {

    /**
     * Stable rule identifier (e.g. {@code "terrain_fit"}, {@code "double_door_hinge"}).
     */
    String id();

    /**
     * Runs this rule against {@code ctx} and appends at most {@code cap - issues.size()} issues.
     */
    void check(LintContext ctx, List<ArchitecturalLinter.LintIssue> issues, int cap);

    /**
     * Immutable context shared across all lint rules for a single {@link ArchitecturalLinter#lint} pass.
     */
    record LintContext(
            Map<BlockCoord, String> solidBlocks,
            RegionBox region,
            BlockCoord origin,
            TerrainSnapshot terrain,
            Predicate<String> knownBlockIdCheck
    ) {
        /**
         * Returns the terrain ground Y converted to scene-local coordinates, if {@code (localX, localZ)}
         * falls inside the sampled terrain snapshot and has a valid ground column.
         */
        public OptionalInt localGroundY(int localX, int localZ) {
            if (terrain == null) {
                return OptionalInt.empty();
            }
            int tx = origin.x() + localX - terrain.region().min().x();
            int tz = origin.z() + localZ - terrain.region().min().z();
            if (tx < 0 || tx >= terrain.region().sizeX() || tz < 0 || tz >= terrain.region().sizeZ()) {
                return OptionalInt.empty();
            }
            int worldGroundY = terrain.groundY(tx, tz);
            if (worldGroundY == TerrainSnapshot.NO_GROUND) {
                return OptionalInt.empty();
            }
            return OptionalInt.of(worldGroundY - origin.y());
        }
    }
}
