package mcai.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TemplateStoreTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void saveListLoadRoundtrip(@TempDir Path dir) {
        TemplateStore store = new TemplateStore(dir.resolve("templates"));
        ObjectNode bounds = MAPPER.createObjectNode();
        bounds.putArray("min").add(0).add(0).add(0);
        bounds.putArray("max").add(0).add(0).add(0);
        store.save("shed", bounds, MAPPER.createArrayNode()
            .add(MAPPER.createObjectNode().put("op", "set_block").put("x", 0).put("y", 0).put("z", 0)
                .put("block", "minecraft:stone")));
        assertTrue(store.exists("shed"));
        assertTrue(store.list().contains("shed"));
        assertEquals("shed", store.load("shed").name());
    }

    @Test
    void builtinTemplatesAreListedAndLoaded(@TempDir Path dir) {
        TemplateStore store = new TemplateStore(dir.resolve("templates"));
        for (String name : TemplateStore.BUILTINS) {
            assertTrue(store.exists(name), "missing builtin " + name);
            assertTrue(store.list().contains(name));
            var def = store.load(name);
            assertEquals(name, def.name());
            assertTrue(def.ops().size() > 0, "builtin has no ops: " + name);
        }
        assertEquals(List.of("hut-8x8", "tower-r6", "walkway-4x16"), TemplateStore.BUILTINS);
    }
}
