package io.github.oftx.aedix.core.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegionBoxTest {

    @Test
    void normalizesUnorderedCornersAndComputesVolume() {
        RegionBox box = RegionBox.fromCorners(
                new BlockCoord(10, 64, -5),
                new BlockCoord(4, 70, 3)
        );

        assertEquals(new BlockCoord(4, 64, -5), box.min());
        assertEquals(new BlockCoord(10, 70, 3), box.max());
        assertEquals(7, box.sizeX());
        assertEquals(7, box.sizeY());
        assertEquals(9, box.sizeZ());
        assertEquals(441L, box.volume());
    }

    @Test
    void checksInclusiveContainment() {
        RegionBox box = RegionBox.fromCorners(new BlockCoord(0, 0, 0), new BlockCoord(2, 2, 2));

        assertTrue(box.contains(new BlockCoord(0, 0, 0)));
        assertTrue(box.contains(new BlockCoord(2, 2, 2)));
        assertFalse(box.contains(new BlockCoord(3, 1, 1)));
        assertFalse(box.contains(new BlockCoord(1, -1, 1)));
    }

    @Test
    void rejectsInvertedDirectConstruction() {
        assertThrows(IllegalArgumentException.class, () ->
                new RegionBox(new BlockCoord(5, 0, 0), new BlockCoord(4, 0, 0)));
    }
}
