package io.github.oftx.aedix.core.script;

import io.github.oftx.aedix.core.AedixException;
import io.github.oftx.aedix.core.AedixException.ErrorCode;
import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.core.script.AedixScriptEngine.ScriptLimits;
import io.github.oftx.aedix.core.script.AedixScriptEngine.ScriptResult;
import io.github.oftx.aedix.core.terrain.TerrainSampler;
import io.github.oftx.aedix.core.terrain.TerrainSnapshot;
import io.github.oftx.aedix.world.WorldReader;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AedixScriptEngineTest {

    @Test
    void buildsSlopeAdaptedStructureWithFunctionsCurvesAndTerrainQueries() {
        RegionBox region = RegionBox.fromCorners(new BlockCoord(0, 60, 0), new BlockCoord(9, 75, 9));
        WorldReader slopedWorld = new WorldReader() {
            @Override public boolean isWorldLoaded() { return true; }
            @Override public String currentDimensionId() { return "minecraft:overworld"; }
            @Override public int minBuildY() { return -64; }
            @Override public int maxBuildY() { return 319; }
            @Override public String getBlockId(BlockCoord c) {
                int surfaceY = 62 + (c.x() / 3); // slopes from 62 to 65
                if (c.z() == 9 && c.y() == 63) return "minecraft:water";
                return c.y() <= surfaceY ? "minecraft:grass_block" : "minecraft:air";
            }
            @Override public String getBlockStateString(BlockCoord c) { return getBlockId(c); }
        };
        TerrainSnapshot terrain = TerrainSampler.sample(slopedWorld, region);

        String script = """
                // Build sloped foundation pillars & an arch on dry ground
                let palette = ["minecraft:cobblestone", "minecraft:stone_bricks", "minecraft:andesite"];
                fn pillar(x, z, topY) {
                    let gy = groundY(x, z);
                    for y in range(gy, topY + 1) {
                        set(x, y, z, palettePick(palette, x, y, z));
                    }
                }
                for x in range(1, 7) {
                    if (!isWater(x, 2)) {
                        pillar(x, 2, 7);
                    }
                }
                arch(1, 7, 2, 6, 7, 2, 3, "minecraft:oak_planks");
                log("done", sizeX());
                """;

        ScriptResult res = AedixScriptEngine.execute(script, region, terrain, ScriptLimits.defaults());
        assertFalse(res.blocks().isEmpty());
        // x=1 has world groundY=62 => local groundY=2
        assertTrue(res.blocks().containsKey(new BlockCoord(1, 2, 2)));
        assertTrue(res.blocks().containsKey(new BlockCoord(1, 7, 2)));
        // Arch apex should reach around y=10 at x=3 or 4
        assertTrue(res.blocks().containsKey(new BlockCoord(3, 10, 2))
                || res.blocks().containsKey(new BlockCoord(4, 10, 2)));
        assertEquals(1, res.logs().size());
        assertEquals("done 10", res.logs().get(0));
    }

    @Test
    void enforcesStepLimitOnInfiniteLoop() {
        RegionBox region = RegionBox.fromCorners(new BlockCoord(0, 0, 0), new BlockCoord(7, 7, 7));
        AedixException ex = assertThrows(AedixException.class, () ->
                AedixScriptEngine.execute("while (true) { let x = 1; }", region, null, new ScriptLimits(500, 1000, 1000)));
        assertEquals(ErrorCode.SCRIPT_LIMIT_EXCEEDED, ex.code());
    }

    @Test
    void enforcesRecursionDepthLimit() {
        RegionBox region = RegionBox.fromCorners(new BlockCoord(0, 0, 0), new BlockCoord(7, 7, 7));
        String script = """
                fn boom(n) { return boom(n + 1); }
                boom(0);
                """;
        AedixException ex = assertThrows(AedixException.class, () ->
                AedixScriptEngine.execute(script, region, null, ScriptLimits.defaults()));
        assertEquals(ErrorCode.SCRIPT_LIMIT_EXCEEDED, ex.code());
    }
}
