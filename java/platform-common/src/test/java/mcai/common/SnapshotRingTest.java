package mcai.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SnapshotRingTest {
    @Test
    void keepsOnlyLastEightSnapshots() {
        SnapshotRing ring = new SnapshotRing(8);
        for (long seq = 1; seq <= 10; seq++) {
            ring.push(new SnapshotRing.Snap(seq, "r" + seq, 0, 0, 0, new byte[]{(byte) seq}));
        }
        assertEquals(8, ring.size());
        assertTrue(ring.get(1).isEmpty());
        assertEquals(10, ring.latest().orElseThrow().seq());
        assertTrue(ring.get(3).isPresent());
    }
}
