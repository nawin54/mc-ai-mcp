package mcai.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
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
}
