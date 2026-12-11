package mcai.core.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** plan_layout parity with the TS computePlan: golden hotel, fit-check, apply path. */
class PlanLayoutTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    // TEST_3 golden hotel: 43x23 footprint, 5 floors x 5, corridor 3, stair 5x5.
    private static final String HOTEL = "{\"origin\":[0,100,0],\"footprint\":{\"dx\":43,\"dz\":23},"
        + "\"floors\":5,\"floor_height\":5,"
        + "\"materials\":{\"wall\":\"minecraft:white_concrete\",\"floor\":\"minecraft:smooth_stone\","
        + "\"column\":\"minecraft:quartz_block\",\"window\":\"minecraft:glass\"},"
        + "\"corridor_width\":3,\"room\":{\"dx\":10,\"dz\":9},\"window_spacing\":3,"
        + "\"stair_core\":{\"dx\":5,\"dz\":5,\"position\":\"nw\"},\"roof\":true}";

    private static final class Harness {
        final SessionRegistry sessions = new SessionRegistry(256, 128, 256, 60_000);
        final OpJournal journal = new OpJournal();
        final AtomicInteger applied = new AtomicInteger();
        final AtomicInteger kicks = new AtomicInteger();
        final ToolRouter router;

        Harness() {
            ToolRouter.Applier applier = (sid, op, s) -> {
                journal.ack(sid, op.seq(), "applied", null);
                applied.incrementAndGet();
            };
            ToolRouter.HeightmapProvider hm = s -> List.of("zz", "zz");
            router = new ToolRouter(sessions, journal, applier, sid -> kicks.incrementAndGet(), hm, () -> 0L, 3, 262_144);
            // v0.15.0 flipped the release default to askeverytime; direct-call fixtures stay on fullaccess.
            router.setAccessMode(mcai.core.AccessMode.FULL_ACCESS);
        }

        JsonNode ok(String tool, String json) throws Exception {
            ToolRouter.Result r = router.handle(tool, MAPPER.readTree(json));
            if (!r.ok()) throw new AssertionError(tool + " failed: " + r.error() + " [" + r.code() + "]");
            return r.body();
        }

        ToolRouter.Result result(String tool, String json) throws Exception {
            return router.handle(tool, MAPPER.readTree(json));
        }
    }

    @Test
    void goldenHotelPlanMatchesTsCounts() throws Exception {
        JsonNode plan = PlanLayout.build(MAPPER.readTree(HOTEL));
        assertTrue(plan.path("ok").asBoolean(), plan.toString());
        JsonNode s = plan.path("summary");
        assertEquals(7, s.path("rooms_per_floor").asInt(), "8 slots - 1 replaced by the stair core");
        assertEquals(35, s.path("total_rooms").asInt());
        assertEquals(4, s.path("columns_per_row").asInt());
        assertEquals(96, s.path("ops_count").asInt());
        assertEquals(26, s.path("height").asInt());
        assertEquals(12_472, s.path("blocks_estimate").asInt());
        JsonNode ops = plan.path("ops");
        assertEquals(96, ops.size());
        assertEquals("floor_slab", ops.get(0).path("op").asText());
        assertEquals("floor_slab", ops.get(ops.size() - 1).path("op").asText(), "roof slab closes the plan");
        assertEquals("wall_run", ops.get(1).path("op").asText());
    }

    @Test
    void withoutStairAndRoofRoomsAndOpsChange() throws Exception {
        String json = HOTEL.replace("\"stair_core\":{\"dx\":5,\"dz\":5,\"position\":\"nw\"},", "")
            .replace("\"roof\":true", "\"roof\":false");
        JsonNode plan = PlanLayout.build(MAPPER.readTree(json));
        assertTrue(plan.path("ok").asBoolean(), plan.toString());
        assertEquals(8, plan.path("summary").path("rooms_per_floor").asInt());
        assertEquals(85, plan.path("summary").path("ops_count").asInt());
    }

    @Test
    void depthMismatchSuggestsNumbers() throws Exception {
        JsonNode plan = PlanLayout.build(MAPPER.readTree(HOTEL.replace("\"dz\":9", "\"dz\":4")));
        assertFalse(plan.path("ok").asBoolean());
        assertEquals("fit", plan.path("code").asText());
        assertEquals(9, plan.path("suggestions").path("room_dz").asInt());
        assertEquals(13, plan.path("suggestions").path("footprint_dz").asInt());
        assertTrue(plan.path("error").asText().contains("interior depth 21"));
    }

    @Test
    void dryRunNeedsNoSessionAndJournalsNothing() throws Exception {
        Harness h = new Harness();
        JsonNode plan = h.ok("plan_layout", HOTEL);
        assertTrue(plan.path("ok").asBoolean());
        assertEquals(96, plan.path("ops").size());
        assertEquals(0, h.journal.all("none").size());
    }

    @Test
    void applyJournalsEveryOpThroughTheApplyOpsPath() throws Exception {
        Harness h = new Harness();
        String sid = h.ok("session_start", "{\"name\":\"hotel\",\"origin\":[0,100,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":43,\"dy\":26,\"dz\":23}}").path("id").asText();
        JsonNode plan = h.ok("plan_layout", HOTEL.replace("{\"origin\"", "{\"session_id\":\"" + sid + "\",\"apply\":true,\"origin\""));
        assertTrue(plan.path("ok").asBoolean());
        JsonNode applied = plan.path("applied");
        assertEquals(96, applied.path("executed").asInt());
        assertEquals(applied.path("seq").asLong() + 95, applied.path("seq_end").asLong());
        assertEquals(96, h.journal.depth(sid), "one journal entry per planned op");
        assertEquals(1, h.kicks.get(), "the batch must kick the drainer exactly once");
        h.router.drain(sid);
        assertEquals(96, h.applied.get());
        assertEquals(0, h.journal.depth(sid));
    }

    @Test
    void applyRejectsSessionTooSmall() throws Exception {
        Harness h = new Harness();
        String sid = h.ok("session_start", "{\"name\":\"small\",\"origin\":[0,100,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":16,\"dy\":8,\"dz\":16}}").path("id").asText();
        ToolRouter.Result r = h.result("plan_layout",
            HOTEL.replace("{\"origin\"", "{\"session_id\":\"" + sid + "\",\"apply\":true,\"origin\""));
        assertFalse(r.ok());
        assertEquals("out_of_extent", r.code());
        assertEquals(0, h.journal.depth(sid));
    }

    // --- advisory limits + confirm (T-089), parity with the TS computePlan ---

    private static final String BIG = HOTEL.replace("\"dx\":43", "\"dx\":300")
        .replace("\"floors\":5", "\"floors\":1")
        .replace("\"window_spacing\":3", "\"window_spacing\":10");

    @Test
    void beyondRecommendedWithoutConfirmNeedsConfirmation() throws Exception {
        JsonNode plan = PlanLayout.build(MAPPER.readTree(BIG));
        assertFalse(plan.path("ok").asBoolean());
        assertEquals("needs_confirmation", plan.path("code").asText());
        JsonNode beyond = plan.path("beyond");
        assertEquals(1, beyond.size(), beyond.toString());
        assertEquals("footprint.dx", beyond.get(0).path("param").asText());
        assertEquals(300, beyond.get(0).path("value").asInt());
        assertEquals(256, beyond.get(0).path("recommended").asInt());
        assertTrue(plan.path("blocks_estimate").asLong() > 0);
        assertTrue(plan.path("advice").asText().contains("confirm:true"));
        assertTrue(plan.path("error").asText().contains("recommended limits"));
    }

    @Test
    void confirmProceedsWithMatchingWarnings() throws Exception {
        JsonNode base = PlanLayout.build(MAPPER.readTree(BIG));
        JsonNode plan = PlanLayout.build(MAPPER.readTree(
            BIG.replace("{\"origin\"", "{\"confirm\":true,\"origin\"")));
        assertTrue(plan.path("ok").asBoolean(), plan.toString());
        JsonNode warnings = plan.path("warnings");
        assertEquals(base.path("beyond").size(), warnings.size());
        assertEquals("footprint.dx", warnings.get(0).path("param").asText());
        assertEquals(300, warnings.get(0).path("value").asInt());
        assertEquals(256, warnings.get(0).path("recommended").asInt());
        assertEquals(plan.path("summary").path("blocks_estimate").asLong(), base.path("blocks_estimate").asLong());
        assertEquals(plan.path("summary").path("ops_count").asInt(), plan.path("ops").size());
    }

    @Test
    void confirmOnRecommendedParamsHasNoWarnings() throws Exception {
        JsonNode plan = PlanLayout.build(MAPPER.readTree(
            HOTEL.replace("{\"origin\"", "{\"confirm\":true,\"origin\"")));
        assertTrue(plan.path("ok").asBoolean(), plan.toString());
        assertFalse(plan.has("warnings"));
        assertEquals(12_472, plan.path("summary").path("blocks_estimate").asInt());
    }

    @Test
    void hardCeilingTooLargeEvenWithConfirm() throws Exception {
        String json = HOTEL.replace("\"dx\":43", "\"dx\":1025")
            .replace("\"window_spacing\":3", "\"window_spacing\":64")
            .replace("{\"origin\"", "{\"confirm\":true,\"origin\"");
        JsonNode plan = PlanLayout.build(MAPPER.readTree(json));
        assertFalse(plan.path("ok").asBoolean());
        assertEquals("too_large", plan.path("code").asText());
        assertTrue(plan.path("error").asText().contains("footprint.dx=1025 (max 1024)"));
    }

    @Test
    void blocksOverHardCeilingTooLarge() throws Exception {
        String json = "{\"origin\":[0,100,0],\"footprint\":{\"dx\":1024,\"dz\":578},\"floors\":4,"
            + "\"floor_height\":3,\"materials\":{\"wall\":\"minecraft:white_concrete\","
            + "\"floor\":\"minecraft:smooth_stone\"},\"corridor_width\":64,"
            + "\"room\":{\"dx\":256,\"dz\":256},\"window_spacing\":32,\"confirm\":true}";
        JsonNode plan = PlanLayout.build(MAPPER.readTree(json));
        assertFalse(plan.path("ok").asBoolean());
        assertEquals("too_large", plan.path("code").asText());
        assertTrue(plan.path("blocks_estimate").asLong() > 2_000_000L);
        assertTrue(plan.path("error").asText().contains("confirm cannot bypass"));
    }

    @Test
    void blocksEstimateAloneNeedsConfirmation() throws Exception {
        String json = "{\"origin\":[0,100,0],\"footprint\":{\"dx\":256,\"dz\":146},\"floors\":13,"
            + "\"floor_height\":16,\"materials\":{\"wall\":\"minecraft:white_concrete\","
            + "\"floor\":\"minecraft:smooth_stone\"},\"corridor_width\":16,"
            + "\"room\":{\"dx\":64,\"dz\":64},\"window_spacing\":32}";
        JsonNode plan = PlanLayout.build(MAPPER.readTree(json));
        assertFalse(plan.path("ok").asBoolean());
        assertEquals("needs_confirmation", plan.path("code").asText());
        JsonNode beyond = plan.path("beyond");
        assertEquals(1, beyond.size(), beyond.toString());
        assertEquals("blocks_estimate", beyond.get(0).path("param").asText());
        assertEquals(300_000, beyond.get(0).path("recommended").asLong());
    }

    @Test
    void routerNeedsConfirmationJournalsNothing() throws Exception {
        Harness h = new Harness();
        String sid = h.ok("session_start", "{\"name\":\"hotel\",\"origin\":[0,100,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":43,\"dy\":26,\"dz\":23}}").path("id").asText();
        ToolRouter.Result r = h.result("plan_layout",
            BIG.replace("{\"origin\"", "{\"session_id\":\"" + sid + "\",\"apply\":true,\"origin\""));
        assertTrue(r.ok(), "needs_confirmation travels as a normal tool reply");
        assertEquals("needs_confirmation", r.body().path("code").asText());
        assertEquals(0, h.journal.depth(sid));
    }

    // --- T-093: advisory before ops limits, analytic estimate, chunked batches, compose ---

    // Owner test P1.2: 60x23, floors=80 -> 19 ops/floor = 1520 ops (> 256) but advisory must win.
    private static final String TOWER = "{\"origin\":[0,100,0],\"footprint\":{\"dx\":60,\"dz\":23},"
        + "\"floors\":80,\"floor_height\":5,\"materials\":{\"wall\":\"minecraft:white_concrete\","
        + "\"floor\":\"minecraft:smooth_stone\",\"column\":\"minecraft:quartz_block\","
        + "\"window\":\"minecraft:glass\"},\"corridor_width\":3,\"room\":{\"dx\":10,\"dz\":9},"
        + "\"window_spacing\":3,\"door\":{\"w\":1,\"h\":3}}";

    @Test
    void manyFloorsNeedsConfirmationBeforeOpsLimit() throws Exception {
        JsonNode plan = PlanLayout.build(MAPPER.readTree(TOWER));
        assertFalse(plan.path("ok").asBoolean());
        assertEquals("needs_confirmation", plan.path("code").asText(), plan.toString());
        JsonNode beyond = plan.path("beyond");
        assertEquals(1, beyond.size(), beyond.toString());
        assertEquals("floors", beyond.get(0).path("param").asText());
        assertEquals(80, beyond.get(0).path("value").asInt());
        assertEquals(64, beyond.get(0).path("recommended").asInt());
        assertEquals(242_557, plan.path("blocks_estimate").asLong(), "analytic estimate before op generation");
        assertTrue(plan.path("advice").asText().contains("confirm:true"));
    }

    @Test
    void confirmBeyondOpsMaxReturnsChunkedBatches() throws Exception {
        JsonNode plan = PlanLayout.build(MAPPER.readTree(
            TOWER.replace("{\"origin\"", "{\"confirm\":true,\"origin\"")));
        assertTrue(plan.path("ok").asBoolean(), plan.toString());
        assertFalse(plan.has("ops"), "no single >256 op list may be returned");
        JsonNode batches = plan.path("ops_batches");
        JsonNode s = plan.path("summary");
        assertEquals(1520, s.path("ops_count").asInt());
        assertEquals(6, s.path("batches").asInt());
        assertEquals(6, batches.size());
        long total = 0;
        for (JsonNode b : batches) {
            assertTrue(b.size() <= 256, "batch too large: " + b.size());
            total += b.size();
        }
        assertEquals(1520, total);
        assertEquals("floor_slab", batches.get(0).get(0).path("op").asText());
        JsonNode warnings = plan.path("warnings");
        assertEquals(1, warnings.size(), warnings.toString());
        assertEquals("floors", warnings.get(0).path("param").asText());
        assertEquals(plan.path("summary").path("blocks_estimate").asLong(), 242_557L);
    }

    @Test
    void floorsTwoHundredWithinHardCapStillGatedAdvisory() throws Exception {
        JsonNode plan = PlanLayout.build(MAPPER.readTree(TOWER.replace("\"floors\":80", "\"floors\":200")));
        assertFalse(plan.path("ok").asBoolean());
        if ("too_large".equals(plan.path("code").asText())) {
            assertTrue(plan.path("blocks_estimate").asLong() > 2_000_000L, plan.toString());
        } else {
            assertEquals("needs_confirmation", plan.path("code").asText(), plan.toString());
        }
    }

    @Test
    void longDzFitCarriesComposeSuggestion() throws Exception {
        String json = TOWER.replace("\"dz\":23", "\"dz\":300")
            .replace("{\"origin\"", "{\"confirm\":true,\"origin\"");
        JsonNode plan = PlanLayout.build(MAPPER.readTree(json));
        assertFalse(plan.path("ok").asBoolean());
        assertEquals("fit", plan.path("code").asText());
        assertEquals(23, plan.path("suggestions").path("footprint_dz").asInt());
        assertTrue(plan.path("suggestions").path("compose").asText()
            .contains("split along z into segments with footprint.dz<=256"), plan.toString());
    }

    @Test
    void applyBeyondOpsMaxJournalsEveryOpAcrossBatches() throws Exception {
        Harness h = new Harness();
        String sid = h.ok("session_start", "{\"name\":\"tower\",\"origin\":[0,100,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":60,\"dy\":80,\"dz\":23}}").path("id").asText();
        String json = TOWER.replace("\"floors\":80", "\"floors\":16")
            .replace("\"window_spacing\":3", "\"window_spacing\":10") // one fill_box op per wall at this spacing
            .replace("{\"origin\"", "{\"session_id\":\"" + sid + "\",\"apply\":true,\"origin\"");
        JsonNode plan = h.ok("plan_layout", json);
        assertTrue(plan.path("ok").asBoolean(), plan.toString());
        assertEquals(304, plan.path("summary").path("ops_count").asInt());
        assertEquals(2, plan.path("summary").path("batches").asInt());
        assertEquals(304, plan.path("applied").path("executed").asInt(), plan.path("applied").toString());
        assertEquals(2, plan.path("applied").path("batches").asInt());
        assertEquals(304, h.journal.depth(sid), "one journal entry per planned op across both batches");
        h.router.drain(sid);
        assertEquals(304, h.applied.get());
        assertEquals(0, h.journal.depth(sid));
    }

    @Test
    void applySpacingThreeSplitsFrontWallsIntoApplicableSegments() throws Exception {
        Harness h = new Harness();
        String sid = h.ok("session_start", "{\"name\":\"wide\",\"origin\":[0,100,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":60,\"dy\":5,\"dz\":23}}").path("id").asText();
        String json = "{\"session_id\":\"" + sid + "\",\"apply\":true,\"origin\":[0,100,0],"
            + "\"footprint\":{\"dx\":60,\"dz\":23},\"floors\":1,\"floor_height\":5,"
            + "\"materials\":{\"wall\":\"minecraft:white_concrete\",\"floor\":\"minecraft:smooth_stone\"},"
            + "\"corridor_width\":3,\"room\":{\"dx\":10,\"dz\":9},\"window_spacing\":3,\"roof\":false}";
        JsonNode plan = h.ok("plan_layout", json);
        assertTrue(plan.path("ok").asBoolean(), plan.toString());
        assertEquals(19, plan.path("summary").path("ops_count").asInt(), "one sugar op per wall");
        assertEquals(19, plan.path("applied").path("executed").asInt());
        // ground front (21 openings) and back wall (20 windows) each split into two fill_box ops
        assertEquals(21, h.journal.depth(sid), "journaled ops exceed ops_count by the two wall splits");
        for (OpJournal.JOp op : h.journal.queued(sid)) {
            assertEquals("fill_box", op.type());
            JsonNode holes = op.payload().path("holes");
            assertTrue(holes.isMissingNode() || holes.size() <= 16, "holes over the fill_box cap");
        }
        h.router.drain(sid);
        assertEquals(21, h.applied.get());
        assertEquals(0, h.journal.depth(sid));
    }
}
