package mcai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WatermarkStoreTest {
    @Test
    void watermarkPersistsAcrossInstances(@TempDir Path dir) {
        Path file = dir.resolve("wm.json");
        WatermarkStore a = new WatermarkStore(file);
        a.mark("s1", 42);
        assertEquals(42, new WatermarkStore(file).lastApplied("s1"));
    }

    @Test
    void ignoresLowerSeq(@TempDir Path dir) {
        WatermarkStore store = new WatermarkStore(dir.resolve("wm.json"));
        store.mark("s1", 10);
        store.mark("s1", 4);
        assertEquals(10, store.lastApplied("s1"));
        assertEquals(0, store.lastApplied("unknown"));
    }
}
