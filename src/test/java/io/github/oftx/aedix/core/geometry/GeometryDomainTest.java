package io.github.oftx.aedix.core.geometry;

import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeometryDomainTest {

    @Test
    void rotatesAndMirrorsLayerCoordinatesAndBlockStates() {
        Map<BlockCoord, String> src = new LinkedHashMap<>();
        src.put(new BlockCoord(2, 1, 1), "minecraft:oak_stairs[facing=north,half=bottom,shape=outer_left]");
        src.put(new BlockCoord(2, 1, 2), "minecraft:oak_log[axis=x]");

        // 90 deg CW around pivot (2,1,2): (2,1,1) -> delta(0,-1) -> (+1,0) => (3,1,2), north -> east, axis x -> z
        var rotated = LayerTransformer.transform(src, 90, "none", new BlockCoord(1, 0, 0), new BlockCoord(2, 1, 2));
        assertEquals("minecraft:oak_stairs[facing=east,half=bottom,shape=outer_left]",
                rotated.blocks().get(new BlockCoord(4, 1, 2)));
        assertEquals("minecraft:oak_log[axis=z]",
                rotated.blocks().get(new BlockCoord(3, 1, 2)));

        // Mirror across X flips outer_left -> outer_right
        var mirrored = LayerTransformer.transform(
                Map.of(new BlockCoord(3, 1, 2), "minecraft:oak_door[facing=east,half=lower,hinge=left]"),
                0, "x", new BlockCoord(0, 0, 0), new BlockCoord(2, 1, 2));
        assertEquals("minecraft:oak_door[facing=west,half=lower,hinge=right]",
                mirrored.blocks().get(new BlockCoord(1, 1, 2)));
    }

    @Test
    void autoConnectsStairsFencesWallsPanesAndDoors() {
        RegionBox region = RegionBox.fromCorners(new BlockCoord(0, 0, 0), new BlockCoord(9, 9, 9));
        Map<BlockCoord, String> layer = new LinkedHashMap<>();
        // Corner stair: (2,1,2) facing north, with perpendicular stair at front (2,1,1) facing west -> outer_left
        layer.put(new BlockCoord(2, 1, 2), "minecraft:oak_stairs[facing=north,half=bottom]");
        layer.put(new BlockCoord(2, 1, 1), "minecraft:oak_stairs[facing=west,half=bottom]");
        // Fence next to solid stone block
        layer.put(new BlockCoord(5, 1, 5), "minecraft:oak_fence");
        layer.put(new BlockCoord(6, 1, 5), "minecraft:stone_bricks");
        // Lower door missing upper half
        layer.put(new BlockCoord(4, 1, 2), "minecraft:oak_door[facing=south,half=lower,hinge=left]");

        var res = AutoConnector.connect(layer, layer, region);
        assertEquals("minecraft:oak_stairs[facing=north,half=bottom,shape=outer_left]",
                res.updatedLayerBlocks().get(new BlockCoord(2, 1, 2)));
        assertTrue(res.updatedLayerBlocks().get(new BlockCoord(5, 1, 5)).contains("east=true"));
        assertTrue(res.updatedLayerBlocks().get(new BlockCoord(5, 1, 5)).contains("west=false"));
        assertEquals("minecraft:oak_door[facing=south,half=upper,hinge=left]",
                res.updatedLayerBlocks().get(new BlockCoord(4, 2, 2)));
        assertEquals(1, res.doorsCompleted());
    }
}
