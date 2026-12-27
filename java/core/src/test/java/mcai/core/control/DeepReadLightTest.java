package mcai.core.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class DeepReadLightTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void aggregatesChannelsHistogramAndDarkCells() throws Exception {
        // 2x1x2 box: (0,0) dark, (1,0) block-lit, (2,0) sky-lit, (3,0) bright
        DeepRead.LightSource src = (x, y, z) -> switch (x) {
            case 0 -> new DeepRead.LightSample(2, 1, 0);
            case 1 -> new DeepRead.LightSample(12, 3, 0);
            case 2 -> new DeepRead.LightSample(1, 14, 0);
            default -> new DeepRead.LightSample(15, 4, 0);
        };
        JsonNode out = MAPPER.valueToTree(DeepRead.light(src, 0, 0, 0, 3, 0, 0, 8));
        assertEquals(4, out.path("cells").asInt());
        assertEquals(8, out.path("threshold").asInt());
        // effective = max(block, sky): 2,12,14,15 -> min 2 max 15 avg 10.75
        assertEquals(2, out.path("effective").path("min").asInt());
        assertEquals(15, out.path("effective").path("max").asInt());
        assertEquals(10.75, out.path("effective").path("avg").asDouble());
        assertEquals(1, out.path("effective").path("histogram").get(2).asInt());
        assertEquals(1, out.path("effective").path("histogram").get(15).asInt());
        // dark cells (<8): only x=0
        assertEquals(1, out.path("dark_total").asInt());
        assertEquals(1, out.path("dark").size());
        assertEquals(0, out.path("dark").get(0).path("pos").get(0).asInt());
        assertEquals(2, out.path("dark").get(0).path("block").asInt());
        assertEquals(1, out.path("dark").get(0).path("sky").asInt());
        assertEquals(false, out.path("truncated").asBoolean());
    }

    @Test
    void capsDarkRowsAndMarksTruncated() {
        DeepRead.LightSource dark = (x, y, z) -> new DeepRead.LightSample(0, 0, 0);
        JsonNode out = MAPPER.valueToTree(DeepRead.light(dark, 0, 0, 0, 300, 0, 0, 8));
        assertEquals(301, out.path("dark_total").asInt());
        assertEquals(DeepRead.DARK_LIMIT, out.path("dark").size());
        assertTrue(out.path("truncated").asBoolean());
    }

    @Test
    void supportsTotalOnlyChannels() {
        DeepRead.LightSource total = (x, y, z) -> new DeepRead.LightSample(null, null, x == 0 ? 3 : 12);
        JsonNode out = MAPPER.valueToTree(DeepRead.light(total, 0, 0, 0, 1, 0, 0, 8));
        assertTrue(out.has("block"));
        assertNull(out.get("block").textValue());
        assertTrue(out.get("block").isNull());
        assertTrue(out.get("sky").isNull());
        assertEquals(7.5, out.path("effective").path("avg").asDouble());
        assertEquals(1, out.path("dark_total").asInt());
        assertTrue(out.path("dark").get(0).path("block").isNull());
        assertTrue(out.path("dark").get(0).path("sky").isNull());
    }
}
