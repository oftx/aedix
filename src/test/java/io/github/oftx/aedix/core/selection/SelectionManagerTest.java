package io.github.oftx.aedix.core.selection;

import io.github.oftx.aedix.core.model.BlockCoord;
import io.github.oftx.aedix.core.model.RegionBox;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SelectionManagerTest {

    @Test
    void setsCornersComputesRegionAndIncrementsRevision() {
        SelectionManager manager = new SelectionManager(() -> 1_000);

        SelectionState s1 = manager.setPos1(new BlockCoord(0, 64, 0));
        assertFalse(s1.hasCompleteRegion());
        assertEquals(1, s1.revision());

        SelectionState s2 = manager.setPos2(new BlockCoord(9, 73, 9));
        assertTrue(s2.hasCompleteRegion());
        assertEquals(1_000L, s2.region().orElseThrow().volume());
        assertEquals(2, s2.revision());
    }

    @Test
    void rejectsSelectionExceedingVolumeLimit() {
        SelectionManager manager = new SelectionManager(() -> 100);
        manager.setPos1(new BlockCoord(0, 0, 0));

        assertThrows(IllegalArgumentException.class, () ->
                manager.setPos2(new BlockCoord(10, 10, 10)));
        assertFalse(manager.snapshot().hasCompleteRegion());
    }

    @Test
    void enforcesWriteLockContainmentAndWritability() {
        SelectionManager manager = new SelectionManager(() -> 10_000);
        manager.setPos1(new BlockCoord(0, 60, 0));
        manager.setPos2(new BlockCoord(10, 70, 10));

        RegionBox subLock = RegionBox.fromCorners(new BlockCoord(2, 62, 2), new BlockCoord(5, 65, 5));
        SelectionState locked = manager.setWriteLock(subLock);

        assertTrue(locked.isWritable(new BlockCoord(3, 63, 3)));
        assertFalse(locked.isWritable(new BlockCoord(1, 63, 1)));

        RegionBox outOfBoundsLock = RegionBox.fromCorners(new BlockCoord(8, 60, 8), new BlockCoord(12, 65, 12));
        assertThrows(IllegalArgumentException.class, () -> manager.setWriteLock(outOfBoundsLock));

        SelectionState unlocked = manager.clearWriteLock();
        assertTrue(unlocked.isWritable(new BlockCoord(1, 63, 1)));
    }
}
