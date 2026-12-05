package mcai.core.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class EffortMapTest {
    @Test
    void tableMatchesSpec() {
        assertNull(EffortMap.of(EffortMap.Effort.OFF).reasoningEffort());
        assertEquals(1024, EffortMap.of(EffortMap.Effort.OFF).maxOutputTokens());
        assertEquals("low", EffortMap.of(EffortMap.Effort.LOW).reasoningEffort());
        assertEquals("medium", EffortMap.of(EffortMap.Effort.MED).reasoningEffort());
        assertEquals("high", EffortMap.of(EffortMap.Effort.HIGH).reasoningEffort());
        assertEquals(16384, EffortMap.of(EffortMap.Effort.MAX).maxOutputTokens());
    }

    @Test
    void parseAcceptsShorthands() {
        assertEquals(EffortMap.Effort.OFF, EffortMap.parse(""));
        assertEquals(EffortMap.Effort.MED, EffortMap.parse("medium"));
        assertEquals(EffortMap.Effort.MED, EffortMap.parse("med"));
        assertThrows(IllegalArgumentException.class, () -> EffortMap.parse("turbo"));
    }
}
