package mcai.paper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class PlanApprovalTest {

    private static PlanDraft.Draft parse(String opsJson) {
        return PlanDraft.parse("{\"ops\":" + opsJson + "}", 40);
    }

    @Test
    void parseValidPlanKeepsAllowedSteps() {
        PlanDraft.Draft d = parse("["
            + "{\"tool\":\"fill_box\",\"arguments\":{\"box\":{\"min\":[0,64,0],\"max\":[7,64,7]},"
            + "\"block\":\"minecraft:stone\"}},"
            + "{\"tool\":\"set_block\",\"arguments\":{\"pos\":[3,65,3],\"block\":\"minecraft:gold_block\"}}]");
        assertEquals(2, d.steps().size());
        assertEquals(0, d.disallowed());
        assertEquals("fill_box", d.steps().get(0).tool());
        assertEquals("minecraft:stone", d.steps().get(0).args().path("block").asText());
    }

    @Test
    void parseStripsCodeFences() {
        PlanDraft.Draft d = PlanDraft.parse("```json\n{\"ops\":[{\"tool\":\"undo_last\",\"arguments\":{}}]}\n```", 40);
        assertEquals(1, d.steps().size());
        assertEquals("undo_last", d.steps().get(0).tool());
    }

    @Test
    void parseRejectsGarbage() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
            () -> PlanDraft.parse("sorry, I cannot do that", 40));
        assertEquals("plan_parse", e.getMessage());
        assertThrows(IllegalStateException.class, () -> PlanDraft.parse("{\"ops\":\"nope\"}", 40));
    }

    @Test
    void parseRejectsOversizedPlans() {
        StringBuilder ops = new StringBuilder("[");
        for (int i = 0; i < 5; i++) {
            if (i > 0) ops.append(',');
            ops.append("{\"tool\":\"undo_last\",\"arguments\":{}}");
        }
        ops.append(']');
        IllegalStateException e = assertThrows(IllegalStateException.class,
            () -> PlanDraft.parse("{\"ops\":" + ops + "}", 4));
        assertEquals("plan_too_large", e.getMessage());
    }

    @Test
    void parseCountsDisallowedAndEntityOps() {
        PlanDraft.Draft d = parse("["
            + "{\"tool\":\"summon_mob\",\"arguments\":{\"pos\":[1,2,3],\"type\":\"minecraft:cow\"}},"
            + "{\"tool\":\"teleport_all\",\"arguments\":{}},"
            + "{\"tool\":\"fill_box\",\"arguments\":{\"box\":{\"min\":[0,0,0],\"max\":[1,1,1]},"
            + "\"block\":\"minecraft:dirt\"}}]");
        assertEquals(1, d.steps().size());
        assertEquals(2, d.disallowed());
        assertEquals(1, d.entityOps());
    }

    @Test
    void summarizeUnionsBoxesAndCountsPalette() {
        PlanDraft.Draft d = parse("["
            + "{\"tool\":\"fill_box\",\"arguments\":{\"box\":{\"min\":[10,64,10],\"max\":[19,64,19]},"
            + "\"block\":\"minecraft:stone\"}},"
            + "{\"tool\":\"set_block\",\"arguments\":{\"pos\":[0,70,0],\"block\":\"minecraft:glass\"}},"
            + "{\"tool\":\"set_block\",\"arguments\":{\"pos\":[1,70,1],\"block\":\"minecraft:glass\"}}]");
        PlanDraft.Summary s = PlanDraft.summarize(d.steps(), d.entityOps());
        assertEquals(3, s.ops());
        assertTrue(s.hasBox());
        assertEquals(0, s.min()[0]);
        assertEquals(64, s.min()[1]);
        assertEquals(0, s.min()[2]);
        assertEquals(19, s.max()[0]);
        assertEquals(70, s.max()[1]);
        assertEquals(19, s.max()[2]);
        assertEquals(2, s.palette().size());
        assertEquals("minecraft:glass", s.palette().get(0).block());
        assertEquals(2, s.palette().get(0).count());
        assertEquals("minecraft:stone", s.palette().get(1).block());
    }

    @Test
    void summarizeClipCloneRegionToDst() {
        PlanDraft.Draft d = parse("[{\"tool\":\"clone_region\",\"arguments\":{"
            + "\"src\":{\"min\":[0,64,0],\"max\":[9,64,9]},\"dst\":[100,64,100]}}]");
        PlanDraft.Summary s = PlanDraft.summarize(d.steps(), 0);
        assertTrue(s.hasBox());
        assertEquals(0, s.min()[0]);
        assertEquals(109, s.max()[0]);
        assertEquals(109, s.max()[2]);
    }

    @Test
    void summarizeWithoutSpatialOpsHasNoBox() {
        PlanDraft.Draft d = parse("[{\"tool\":\"queue_control\",\"arguments\":{\"action\":\"pause\"}}]");
        PlanDraft.Summary s = PlanDraft.summarize(d.steps(), 0);
        assertFalse(s.hasBox());
        assertEquals(1, s.ops());
        assertTrue(s.palette().isEmpty());
    }

    @Test
    void previewLinesMentionOpsBboxAndPalette() {
        PlanDraft.Draft d = parse("[{\"tool\":\"fill_box\",\"arguments\":"
            + "{\"box\":{\"min\":[0,64,0],\"max\":[7,64,7]},\"block\":\"minecraft:stone\"}}]");
        PlanDraft.Summary s = PlanDraft.summarize(d.steps(), 2);
        List<String> lines = PlanDraft.previewLines(s);
        assertTrue(lines.get(0).contains("1 ops"));
        assertTrue(lines.get(0).contains("bbox 0,64,0..7,64,7"));
        assertTrue(lines.get(0).contains("(8x1x8)"));
        assertTrue(lines.get(1).contains("minecraft:stone x1"));
        assertTrue(lines.get(2).contains("spawn ops: 2"));
        assertTrue(lines.size() <= 3);
    }

    private static PlanApprovals.Pending pending(String owner, long expiresAt) {
        PlanDraft.Draft d = parse("[{\"tool\":\"undo_last\",\"arguments\":{}}]");
        PlanDraft.Summary s = PlanDraft.summarize(d.steps(), 0);
        return new PlanApprovals.Pending(owner, "sess-1", d.steps(), s, 0, expiresAt);
    }

    @Test
    void acceptResolvesOwnersPlan() {
        PlanApprovals approvals = new PlanApprovals();
        PlanApprovals.Pending p = pending("player-a", 10_000);
        approvals.offer(p);
        PlanApprovals.Decision d = approvals.take("player-a", 5_000);
        assertEquals(PlanApprovals.Status.OK, d.status());
        assertEquals(p, d.plan());
        assertEquals(PlanApprovals.Status.NONE, approvals.take("player-a", 5_001).status());
    }

    @Test
    void ownerMismatchCannotTakeSomeoneElsesPlan() {
        PlanApprovals approvals = new PlanApprovals();
        approvals.offer(pending("player-a", 10_000));
        assertEquals(PlanApprovals.Status.NONE, approvals.take("player-b", 5_000).status());
        assertEquals(1, approvals.size());
        assertEquals(PlanApprovals.Status.OK, approvals.take("player-a", 5_001).status());
    }

    @Test
    void expiredPlanIsReportedAndDropped() {
        PlanApprovals approvals = new PlanApprovals();
        approvals.offer(pending("player-a", 10_000));
        PlanApprovals.Decision d = approvals.take("player-a", 10_001);
        assertEquals(PlanApprovals.Status.EXPIRED, d.status());
        assertNotNull(d.plan());
        assertEquals(0, approvals.size());
    }

    @Test
    void reofferReplacesOldPlanAndTimeoutNoOps() {
        PlanApprovals approvals = new PlanApprovals();
        PlanApprovals.Pending first = pending("player-a", 10_000);
        PlanApprovals.Pending second = pending("player-a", 20_000);
        approvals.offer(first);
        approvals.offer(second);
        assertFalse(approvals.expireIfCurrent("player-a", first));
        assertTrue(approvals.expireIfCurrent("player-a", second));
        assertEquals(PlanApprovals.Status.NONE, approvals.take("player-a", 5_000).status());
    }

    @Test
    void cancelDiscardsPlanWithoutSideEffects() {
        PlanApprovals approvals = new PlanApprovals();
        approvals.offer(pending("player-a", 10_000));
        PlanApprovals.Decision d = approvals.take("player-a", 5_000);
        assertEquals(PlanApprovals.Status.OK, d.status());
        assertEquals(0, approvals.size());
    }
}
