package io.github.oftx.aedix.core.eval;

import io.github.oftx.aedix.core.lint.ArchitecturalLinter;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.script.AedixScriptEngine;
import io.github.oftx.aedix.core.terrain.TerrainSampler;
import io.github.oftx.aedix.core.terrain.TerrainSnapshot;
import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless A/B generation evaluation harness comparing legacy manual-loop scripts
 * against terrain-adaptive & architectural built-in primitives on synthetic worlds.
 */
class GenerationEvalTest {

    @Test
    void compareLegacyVsUpgradedGenerationPrimitives() {
        StringBuilder sb = new StringBuilder();
        sb.append("\n=== AEDIX GENERATION A/B REPORT (Legacy Loops -> New Primitives) ===\n");
        sb.append("| Task | script_lines (B->N) | script_chars (B->N) | steps (B->N) | blocks (B->N) | floating_cols (B->N) | extra_metric |\n");
        sb.append("|---|---:|---:|---:|---:|---:|---|\n");

        // ==================== Task 1: Slope Cottage on steep_slope ====================
        SyntheticWorlds.Scenario slope = SyntheticWorlds.steepSlope();
        TerrainSnapshot slopeTerrain = TerrainSampler.sample(slope.world(), slope.scanBox());
        BlockCoord slopeOrigin = new BlockCoord(12, 70, 10); // sits right across the X=16 3-block cliff!

        String legacySlopeScript = """
                // Floor at y=1 (world Y=71) with naive flat build (no foundation)
                fill(0, 1, 0, 8, 1, 6, "minecraft:oak_planks");
                hollow(0, 2, 0, 8, 5, 6, "minecraft:stone_bricks");
                fill(1, 2, 1, 7, 5, 5, "minecraft:air");
                // Manual gable roof loops
                for (let step = 0; step <= 4; step = step + 1) {
                    let y = 6 + step;
                    let zL = -1 + step;
                    let zH = 7 - step;
                    for (let x = -1; x <= 9; x = x + 1) {
                        if (zL == zH) {
                            set(x, y, zL, "minecraft:spruce_planks");
                        } else {
                            set(x, y, zL, "minecraft:spruce_stairs[facing=south]");
                            set(x, y, zH, "minecraft:spruce_stairs[facing=north]");
                        }
                    }
                    if (step > 0 && zL + 1 <= zH - 1) {
                        for (let z = zL + 1; z <= zH - 1; z = z + 1) {
                            set(0, y, z, "minecraft:spruce_planks");
                            set(8, y, z, "minecraft:spruce_planks");
                        }
                    }
                }
                // Manual noisy weathering
                let vars = ["minecraft:stone_bricks", "minecraft:cracked_stone_bricks", "minecraft:mossy_stone_bricks"];
                for (let x = 0; x <= 8; x = x + 1) {
                    for (let y = 2; y <= 5; y = y + 1) {
                        for (let z = 0; z <= 6; z = z + 1) {
                            if (get(x, y, z) == "minecraft:stone_bricks") {
                                set(x, y, z, palettePick(vars, x, y, z));
                            }
                        }
                    }
                }
                """;

        String upgradedSlopeScript = """
                foundation(0, 0, 8, 6, 1, "minecraft:cobblestone", "solid");
                fill(0, 1, 0, 8, 1, 6, "minecraft:oak_planks");
                hollow(0, 2, 0, 8, 5, 6, "minecraft:stone_bricks");
                replaceBox(1, 2, 1, 7, 5, 5, "any", "minecraft:air");
                roof(0, 6, 0, 8, 6, "gable", "minecraft:spruce_stairs", "minecraft:spruce_planks", 1, "x");
                weather(0, 2, 0, 8, 5, 6, "minecraft:stone_bricks", ["minecraft:cracked_stone_bricks", "minecraft:mossy_stone_bricks"], 3.0, 0.52);
                """;

        AedixScriptEngine.ScriptResult legacySlopeRes = run(legacySlopeScript, slopeOrigin, slopeTerrain, slope.world());
        AedixScriptEngine.ScriptResult newSlopeRes = run(upgradedSlopeScript, slopeOrigin, slopeTerrain, slope.world());

        int legacyFloatCols = countFloatingFootprintCols(legacySlopeRes.blocks(), 0, 8, 0, 6, 1, slopeOrigin, slopeTerrain);
        int newFloatCols = countFloatingFootprintCols(newSlopeRes.blocks(), 0, 8, 0, 6, 1, slopeOrigin, slopeTerrain);

        ArchitecturalLinter.LintReport newSlopeLint = ArchitecturalLinter.lint(
                newSlopeRes.blocks(), null, slopeOrigin, slopeTerrain, Set.of("floating_support"), 50, null);
        assertEquals(0, newFloatCols, "foundation() must eliminate all floating footprint columns on steep cliff");
        assertTrue(legacyFloatCols > 20, "Legacy flat cottage on cliff should have many floating columns");

        sb.append(String.format(Locale.ROOT,
                "| slope_cottage | %d -> %d | %d -> %d | %d -> %d | %d -> %d | %d -> %d | lint_float_err=%d |\n",
                lineCount(legacySlopeScript), lineCount(upgradedSlopeScript),
                legacySlopeScript.length(), upgradedSlopeScript.length(),
                legacySlopeRes.stepsExecuted(), newSlopeRes.stepsExecuted(),
                legacySlopeRes.blocks().size(), newSlopeRes.blocks().size(),
                legacyFloatCols, newFloatCols,
                newSlopeLint.errorCount()));

        // ==================== Task 2: Riverbank Path + Ground-Snapped Trees ====================
        SyntheticWorlds.Scenario river = SyntheticWorlds.riverBank();
        TerrainSnapshot riverTerrain = TerrainSampler.sample(river.world(), river.scanBox());
        BlockCoord riverOrigin = new BlockCoord(0, 64, 0);

        String legacyRiverScript = """
                // Manual straight path across river (writes into water!) + manual tree grounding
                for (let x = 4; x <= 26; x = x + 1) {
                    let z = 6 + floor((x - 4) * 0.8);
                    for (let dz = -1; dz <= 1; dz = dz + 1) {
                        let gy = groundY(x, z + dz);
                        set(x, gy, z + dz, "minecraft:cobblestone");
                    }
                }
                let tx = [6, 12, 22, 26];
                let tz = [5, 8, 25, 27];
                for (let i = 0; i < 4; i = i + 1) {
                    let gx = tx[i];
                    let gz = tz[i];
                    let gy = groundY(gx, gz);
                    for (let dy = 1; dy <= 4; dy = dy + 1) {
                        set(gx, gy + dy, gz, "minecraft:oak_log");
                    }
                }
                """;

        String upgradedRiverScript = """
                groundPath([[4, 6], [14, 14], [26, 24]], 3, "minecraft:cobblestone", "minecraft:mossy_cobblestone");
                let trees = [[6, 5], [12, 8], [22, 25], [26, 27]];
                for t in trees {
                    for dy in range(1, 5) {
                        setOnGround(t[0], dy, t[1], "minecraft:oak_log");
                    }
                }
                """;

        AedixScriptEngine.ScriptResult legacyRiverRes = run(legacyRiverScript, riverOrigin, riverTerrain, river.world());
        AedixScriptEngine.ScriptResult newRiverRes = run(upgradedRiverScript, riverOrigin, riverTerrain, river.world());

        int legacyWaterHits = countWaterHits(legacyRiverRes.blocks(), riverOrigin, riverTerrain);
        int newWaterHits = countWaterHits(newRiverRes.blocks(), riverOrigin, riverTerrain);
        assertEquals(0, newWaterHits, "groundPath must skip water columns cleanly");
        assertTrue(newRiverRes.logs().stream().anyMatch(l -> l.contains("water")),
                "groundPath should log bridge-needed warning when crossing river");

        sb.append(String.format(Locale.ROOT,
                "| river_path_trees | %d -> %d | %d -> %d | %d -> %d | %d -> %d | 0 -> 0 | water_hits %d -> %d |\n",
                lineCount(legacyRiverScript), lineCount(upgradedRiverScript),
                legacyRiverScript.length(), upgradedRiverScript.length(),
                legacyRiverRes.stepsExecuted(), newRiverRes.stepsExecuted(),
                legacyRiverRes.blocks().size(), newRiverRes.blocks().size(),
                legacyWaterHits, newWaterHits));

        // ==================== Task 3: Hollow Organic Dome / Canopy ====================
        SyntheticWorlds.Scenario meadow = SyntheticWorlds.flatMeadow();
        TerrainSnapshot meadowTerrain = TerrainSampler.sample(meadow.world(), meadow.scanBox());
        BlockCoord meadowOrigin = new BlockCoord(16, 64, 16);

        String legacyDomeScript = """
                for (let dy = -6; dy <= 6; dy = dy + 1) {
                    for (let dz = -8; dz <= 8; dz = dz + 1) {
                        for (let dx = -8; dx <= 8; dx = dx + 1) {
                            let d = (dx * dx) / 64 + (dy * dy) / 36 + (dz * dz) / 64;
                            let inner = (dx * dx) / 49 + (dy * dy) / 25 + (dz * dz) / 49;
                            if (d <= 1 && inner >= 1) {
                                set(dx, 8 + dy, dz, "minecraft:cherry_leaves");
                            }
                        }
                    }
                }
                """;

        String upgradedDomeScript = """
                ellipsoid(0, 8, 0, 8, 6, 8, "minecraft:cherry_leaves", true);
                """;

        // Legacy nested loop exceeds even HARD_MAX_STEPS (200,000)! Verify it crashes under hard limits
        // while native ellipsoid() succeeds effortlessly in ~250 steps.
        boolean legacyCrashedAtHardLimit = false;
        try {
            runWithLimits(
                    legacyDomeScript, meadowOrigin, meadowTerrain, meadow.world(),
                    new AedixScriptEngine.ScriptLimits(AedixScriptEngine.HARD_MAX_STEPS, AedixScriptEngine.HARD_TIMEOUT_MS, AedixScriptEngine.DEFAULT_MAX_BLOCKS));
        } catch (io.github.oftx.aedix.core.AedixException ex) {
            legacyCrashedAtHardLimit = (ex.code() == io.github.oftx.aedix.core.AedixException.ErrorCode.SCRIPT_LIMIT_EXCEEDED);
        }
        assertTrue(legacyCrashedAtHardLimit, "Legacy 17x13x17 nested loop exceeds even HARD_MAX_STEPS (200k)");

        AedixScriptEngine.ScriptResult newDomeRes = run(upgradedDomeScript, meadowOrigin, meadowTerrain, meadow.world());

        assertTrue(newDomeRes.stepsExecuted() < 500,
                "Native ellipsoid should execute in <500 VM steps, got " + newDomeRes.stepsExecuted());
        assertTrue(newDomeRes.blocks().size() > 500, "Hollow 8x6x8 ellipsoid should generate a rich shell, got " + newDomeRes.blocks().size());

        sb.append(String.format(Locale.ROOT,
                "| organic_canopy | %d -> %d | %d -> %d | >200000 (CRASH) -> %d | 0 (CRASH) -> %d | 0 -> 0 | step_reduction=>%.0fx |\n",
                lineCount(legacyDomeScript), lineCount(upgradedDomeScript),
                legacyDomeScript.length(), upgradedDomeScript.length(),
                newDomeRes.stepsExecuted(),
                newDomeRes.blocks().size(),
                200000.0 / Math.max(1, newDomeRes.stepsExecuted())));

        System.out.println(sb);
    }

    private static AedixScriptEngine.ScriptResult run(
            String src, BlockCoord origin, TerrainSnapshot terrain, SyntheticWorlds.FakeWorld world
    ) {
        return runWithLimits(src, origin, terrain, world, AedixScriptEngine.ScriptLimits.defaults());
    }

    private static AedixScriptEngine.ScriptResult runWithLimits(
            String src, BlockCoord origin, TerrainSnapshot terrain, SyntheticWorlds.FakeWorld world,
            AedixScriptEngine.ScriptLimits limits
    ) {
        return AedixScriptEngine.execute(
                src, null, origin, terrain,
                (wx, wz) -> TerrainSampler.sampleColumn(world, wx, wz, origin.y() + 24, origin.y() - 24),
                (wx, wy, wz) -> world.getBlockId(new BlockCoord(wx, wy, wz)),
                limits
        );
    }

    private static int countFloatingFootprintCols(
            Map<BlockCoord, String> blocks,
            int x1, int x2, int z1, int z2, int floorY,
            BlockCoord origin, TerrainSnapshot terrain
    ) {
        int floating = 0;
        for (int lx = x1; lx <= x2; lx++) {
            for (int lz = z1; lz <= z2; lz++) {
                int tx = origin.x() + lx - terrain.region().min().x();
                int tz = origin.z() + lz - terrain.region().min().z();
                int groundLocalY = terrain.groundY(tx, tz) - origin.y();
                if (groundLocalY >= floorY - 1) {
                    continue;
                }
                boolean hasSupport = true;
                for (int y = floorY - 1; y > groundLocalY; y--) {
                    String b = blocks.get(new BlockCoord(lx, y, lz));
                    if (b == null || b.isEmpty() || "minecraft:air".equals(b)) {
                        hasSupport = false;
                        break;
                    }
                }
                if (!hasSupport) {
                    floating++;
                }
            }
        }
        return floating;
    }

    private static int countWaterHits(Map<BlockCoord, String> blocks, BlockCoord origin, TerrainSnapshot terrain) {
        int hits = 0;
        for (BlockCoord c : blocks.keySet()) {
            int tx = origin.x() + c.x() - terrain.region().min().x();
            int tz = origin.z() + c.z() - terrain.region().min().z();
            if (tx >= 0 && tx < terrain.region().sizeX() && tz >= 0 && tz < terrain.region().sizeZ()
                    && terrain.isWater(tx, tz)) {
                hits++;
            }
        }
        return hits;
    }

    private static int lineCount(String s) {
        return (int) s.lines().filter(l -> !l.isBlank()).count();
    }
}
