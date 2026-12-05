package mcai.core.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import mcai.core.Rotation;
import org.junit.jupiter.api.Test;

class SessionRegistryTest {
    private SessionRegistry registry() {
        return new SessionRegistry(256, 128, 256, 60_000);
    }

    private SessionRegistry.StartInput input(String name, int x, int z, int dx) {
        return new SessionRegistry.StartInput(name, "paper-1", x, 64, z, Rotation.ZERO, dx, 16, 8, false, 0);
    }

    @Test
    void startsAndRejectsSameAdapterOverlap() {
        SessionRegistry r = registry();
        r.start(input("a", 0, 0, 32));
        assertThrows(IllegalStateException.class, () -> r.start(input("b", 16, 0, 32)));
    }

    @Test
    void allowsDifferentAdapterAndEndFreesLock() {
        SessionRegistry r = registry();
        r.start(input("a", 0, 0, 32));
        SessionRegistry.StartInput other = new SessionRegistry.StartInput("b", "paper-2", 0, 64, 0, Rotation.ZERO, 32, 16, 8, false, 0);
        r.start(other);
        String id = r.list().get(0).id();
        r.end(id);
        assertTrue(r.list().stream().noneMatch(s -> s.id().equals(id)));
    }

    @Test
    void rejectsOversizeExtent() {
        SessionRegistry r = registry();
        SessionRegistry.StartInput big = new SessionRegistry.StartInput("big", "paper-1", 0, 64, 0, Rotation.ZERO, 999, 16, 16, false, 0);
        assertThrows(IllegalStateException.class, () -> r.start(big));
    }

    @Test
    void containsEnforcesBounds() {
        SessionRegistry r = registry();
        SessionRegistry.Session s = r.start(input("a", 10, 10, 8));
        assertTrue(r.contains(s, new mcai.core.Bounds(10, 64, 10, 8, 1, 8)));
        assertTrue(!r.contains(s, new mcai.core.Bounds(9, 64, 10, 1, 1, 1)));
    }

    @Test
    void expiresStaleLocks() {
        SessionRegistry r = registry();
        r.start(input("a", 0, 0, 8));
        r.expireStale(61_000);
        assertEquals(0, r.list().size());
    }
}
