package mcai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TemplateCodecTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void templateRoundtrip(@TempDir Path dir) throws Exception {
        JsonNode bounds = MAPPER.readTree("{\"min\":[0,0,0],\"max\":[1,0,1]}");
        List<JsonNode> ops = List.of(
            MAPPER.readTree("{\"op\":\"fill_box\",\"min\":[0,0,0],\"max\":[1,0,1],\"block\":\"minecraft:stone\"}"));
        Path file = dir.resolve("templates/shed.json");
        TemplateCodec.save(file, new TemplateCodec.TemplateDef("shed", bounds, ops));
        TemplateCodec.TemplateDef loaded = TemplateCodec.load(file);
        assertEquals("shed", loaded.name());
        assertEquals(1, loaded.ops().size());
        assertTrue(loaded.bounds().get("min").isArray());
    }
}
