package mcai.common;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class FramePumpTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void pumpsInBatchesAndResumes() {
        FramePump pump = new FramePump();
        List<JsonNode> frames = new ArrayList<>();
        int total = 200;
        for (int i = 0; i < total; i++) frames.add(MAPPER.createObjectNode().put("i", i));
        pump.push("s1", frames);
        List<Integer> applied = new ArrayList<>();
        int remaining = pump.pump(0, 64, 1000, (sid, frame) -> applied.add(frame.path("i").asInt()));
        assertEquals(total - 64, remaining);
        assertEquals(64, applied.size());
        int guard = 0;
        while (remaining > 0 && guard++ < 10) {
            remaining = pump.pump(0, 64, 1000, (sid, frame) -> applied.add(frame.path("i").asInt()));
        }
        assertEquals(0, remaining);
        assertEquals(total, applied.size());
        for (int i = 0; i < total; i++) assertEquals(i, applied.get(i));
    }

    @Test
    void pauseParksFramesAndResumeReleasesThemInOrder() {
        FramePump pump = new FramePump();
        pump.pause("a");
        pump.push("a", List.of(MAPPER.createObjectNode().put("i", 1), MAPPER.createObjectNode().put("i", 2)));
        pump.push("b", List.of(MAPPER.createObjectNode().put("i", 10)));
        List<String> applied = new ArrayList<>();
        int remaining = pump.pump(0, 10, 1000, (sid, frame) -> applied.add(sid + ":" + frame.path("i").asInt()));
        assertEquals(List.of("b:10"), applied);
        assertEquals(0, remaining, "held frames must not keep the caller re-kicking");
        pump.push("a", List.of(MAPPER.createObjectNode().put("i", 3)));
        pump.resume("a");
        remaining = pump.pump(0, 10, 1000, (sid, frame) -> applied.add(sid + ":" + frame.path("i").asInt()));
        assertEquals(0, remaining);
        assertEquals(List.of("b:10", "a:1", "a:2", "a:3"), applied);
    }

    @Test
    void cancelDropsQueuedAndHeldFrames() {
        FramePump pump = new FramePump();
        pump.pause("a");
        pump.push("a", List.of(MAPPER.createObjectNode().put("i", 1)));
        pump.push("b", List.of(MAPPER.createObjectNode().put("i", 2)));
        List<String> applied = new ArrayList<>();
        pump.pump(0, 10, 1000, (sid, frame) -> applied.add(sid));
        assertEquals(List.of("b"), applied);
        pump.cancel("a");
        pump.pump(0, 10, 1000, (sid, frame) -> applied.add(sid));
        pump.resume("a");
        assertEquals(0, pump.pump(0, 10, 1000, (sid, frame) -> applied.add(sid)));
        assertEquals(List.of("b"), applied);
    }

    @Test
    void keepsPerSessionFramesInOrder() {
        FramePump pump = new FramePump();
        pump.push("a", List.of(MAPPER.createObjectNode().put("i", 1), MAPPER.createObjectNode().put("i", 2)));
        pump.push("b", List.of(MAPPER.createObjectNode().put("i", 10)));
        List<String> applied = new ArrayList<>();
        int remaining = pump.pump(0, 10, 1000, (sid, frame) -> applied.add(sid + ":" + frame.path("i").asInt()));
        assertEquals(0, remaining);
        assertEquals(List.of("a:1", "a:2", "b:10"), applied);
    }
}
