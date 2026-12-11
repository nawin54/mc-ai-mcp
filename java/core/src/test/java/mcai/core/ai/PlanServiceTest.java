package mcai.core.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import mcai.core.Rotation;
import mcai.core.ai.PlanService.PlanResult;
import mcai.core.control.OpJournal;
import mcai.core.control.SessionRegistry;
import mcai.core.control.ToolRouter;
import org.junit.jupiter.api.Test;

class PlanServiceTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final class Harness {
        final SessionRegistry sessions = new SessionRegistry(256, 128, 256, 60_000);
        final OpJournal journal = new OpJournal();
        final AtomicInteger applied = new AtomicInteger();
        final ToolRouter router;
        final SessionRegistry.Session session;

        Harness() {
            router = new ToolRouter(sessions, journal,
                (sid, op, s) -> {
                    journal.ack(sid, op.seq(), "applied", null);
                    applied.incrementAndGet();
                },
                sid -> { }, s -> List.of("zz"), () -> 0L, 512, 100_000);
            // v0.15.0 flipped the release default to askeverytime; direct-call fixtures stay on fullaccess.
            router.setAccessMode(mcai.core.AccessMode.FULL_ACCESS);
            session = sessions.start(new SessionRegistry.StartInput("ai", "paper-1", 0, 64, 0, Rotation.ZERO,
                8, 4, 8, false, 0));
        }
    }

    private static Llm stub(String reply) {
        return (system, user) -> reply;
    }

    @Test
    void plansThroughRouterAndRejectsOutOfExtent() throws Exception {
        Harness h = new Harness();
        String reply = "{\"ops\":["
            + "{\"tool\":\"fill_box\",\"arguments\":{\"box\":{\"min\":[0,64,0],\"max\":[1,64,1]},\"block\":\"minecraft:stone\"}},"
            + "{\"tool\":\"set_block\",\"arguments\":{\"pos\":[2,64,2],\"block\":\"minecraft:torch\"}},"
            + "{\"tool\":\"fill_box\",\"arguments\":{\"box\":{\"min\":[0,64,0],\"max\":[9,64,0]},\"block\":\"minecraft:stone\"}}"
            + "]}";
        PlanResult r = new PlanService(h.router, stub(reply), 40).plan("build a hut", h.session);
        assertEquals(3, r.ops());
        assertEquals(2, r.tickets().size());
        assertEquals(1, r.rejected().size());
        assertEquals("out_of_extent", r.rejected().get(0).code());
        h.router.drain(h.session.id());
        assertEquals(2, h.applied.get());
    }

    @Test
    void rejectsFencedJsonCleanlyAndInvalidPayloads() throws Exception {
        Harness h = new Harness();
        String fenced = "```json\n{\"ops\":[{\"tool\":\"fill_box\",\"arguments\":{\"box\":{\"min\":[0,64,0],\"max\":[1,64,1]},\"block\":\"minecraft:stone\"}}]}\n```";
        PlanResult r = new PlanService(h.router, stub(fenced), 40).plan("x", h.session);
        assertEquals(1, r.tickets().size());

        PlanService bad = new PlanService(h.router, stub("definitely not json"), 40);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> bad.plan("x", h.session));
        assertEquals("plan_parse", e.getMessage());
    }

    @Test
    void enforcesMaxOps() throws Exception {
        Harness h = new Harness();
        StringBuilder ops = new StringBuilder("{\"ops\":[");
        for (int i = 0; i < 5; i++) {
            if (i > 0) ops.append(',');
            ops.append("{\"tool\":\"fill_box\",\"arguments\":{\"box\":{\"min\":[0,64,0],\"max\":[0,64,0]},\"block\":\"minecraft:stone\"}}");
        }
        ops.append("]}");
        PlanService svc = new PlanService(h.router, stub(ops.toString()), 4);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> svc.plan("x", h.session));
        assertEquals("plan_too_large", e.getMessage());
    }

    @Test
    void disallowedToolRejected() throws Exception {
        Harness h = new Harness();
        String reply = "{\"ops\":[{\"tool\":\"get_status\",\"arguments\":{}}]}";
        PlanResult r = new PlanService(h.router, stub(reply), 40).plan("x", h.session);
        assertEquals(0, r.tickets().size());
        assertEquals("tool_not_allowed", r.rejected().get(0).code());
    }
}
