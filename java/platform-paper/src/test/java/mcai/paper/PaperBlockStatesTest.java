package mcai.paper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Bounding/serialization half of the Paper block-state catalog (no live server). */
class PaperBlockStatesTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void boundsPropertiesAndSortsNames() throws Exception {
        List<PaperBlockStates.Prop> props = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            props.add(new PaperBlockStates.Prop("p" + i, List.of("a", "b")));
        }
        JsonNode out = MAPPER.readTree(PaperBlockStates.toJson("minecraft:test", props).toString());
        assertEquals("minecraft:test", out.path("block").asText());
        assertEquals(32, out.path("properties").size());
        assertTrue(out.path("truncated_properties").asBoolean());
        assertEquals("p0", out.path("properties").get(0).path("name").asText());
    }

    @Test
    void boundsValuesPerProperty() throws Exception {
        List<String> values = IntStream.range(0, 70).mapToObj(i -> "v" + i).toList();
        JsonNode out = MAPPER.readTree(PaperBlockStates.toJson("minecraft:test",
            List.of(new PaperBlockStates.Prop("facing", values))).toString());
        assertEquals(64, out.path("value_limit").asInt());
        assertEquals(64, out.path("properties").get(0).path("values").size());
        assertEquals("facing", out.path("truncated_values").get(0).asText());
    }
}
