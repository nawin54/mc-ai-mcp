package mcai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class AccessModeTest {
    @Test
    void parsesCaseInsensitivelyAndTrims() {
        assertEquals(AccessMode.ASK_EVERY_TIME, AccessMode.parse("askEveryTime"));
        assertEquals(AccessMode.AUTO_APPROVE, AccessMode.parse("  autoapprove "));
        assertEquals(AccessMode.FULL_ACCESS, AccessMode.parse("FULLACCESS"));
    }

    @Test
    void unknownAndNullReturnNull() {
        assertNull(AccessMode.parse("nope"));
        assertNull(AccessMode.parse(""));
        assertNull(AccessMode.parse(null));
    }

    @Test
    void developmentDefaultStaysFullAccessUntilReleaseFlip() {
        assertEquals(AccessMode.FULL_ACCESS, AccessMode.DEVELOPMENT_DEFAULT);
        assertEquals("askeverytime", AccessMode.ASK_EVERY_TIME.id());
        assertEquals("autoapprove", AccessMode.AUTO_APPROVE.id());
        assertEquals("fullaccess", AccessMode.FULL_ACCESS.id());
    }
}
