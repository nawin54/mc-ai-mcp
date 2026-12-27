package mcai.paper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.ExecutionException;
import mcai.core.control.NbtOps;
import org.junit.jupiter.api.Test;

class PaperMainThreadFailureTest {
    @Test
    void preservesNbtErrorCodeAndMessageThroughExecutionException() {
        NbtOps.NbtError original = new NbtOps.NbtError("nbt_parse", "SNBT could not be parsed by the server: bad tag");
        RuntimeException mapped = PaperPlugin.mainThreadFailure(new ExecutionException(original));
        assertInstanceOf(NbtOps.NbtError.class, mapped);
        NbtOps.NbtError nbt = (NbtOps.NbtError) mapped;
        assertEquals("nbt_parse", nbt.code());
        assertEquals(original.getMessage(), nbt.getMessage());
    }

    @Test
    void keepsGenericDeepReadUnavailableForOtherFailures() {
        RuntimeException mapped = PaperPlugin.mainThreadFailure(new RuntimeException("boom"));
        assertInstanceOf(IllegalStateException.class, mapped);
        assertEquals("deep read unavailable", mapped.getMessage());
        assertTrue(mapped.getCause() == null);
    }
}
