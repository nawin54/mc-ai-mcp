package mcai.core.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import mcai.core.AccessMode;
import org.junit.jupiter.api.Test;

/** v0.15.0 plan approval flow: registry limits, requester binding, decisions, execution. */
class PlanFlowTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final class Harness {
        final SessionRegistry sessions = new SessionRegistry(256, 128, 256, 3_600_000);
        final OpJournal journal = new OpJournal();
        final AtomicLong clock = new AtomicLong(1_000_000L);
        final List<Map<String, Object>> players = new ArrayList<>();
        final List<String> prompts = new ArrayList<>();
        final List<String> actionLog = new ArrayList<>();
        final ToolRouter router;
        int failActionAt = -1;

        Harness() {
            router = new ToolRouter(sessions, journal,
                (sid, op, s) -> journal.ack(sid, op.seq(), "applied", null),
                sid -> { }, s -> List.of("zz"), clock::get, 512, ToolRouter.DEFAULT_BULK_CALL_CAP);
            players.add(Map.of("name", "Alice"));
            players.add(Map.of("name", "Bob"));
            router.setPlayerProvider(() -> players);
            router.setPlanPrompt((player, planId, summary, batches, actions, ttl) -> {
                prompts.add(player + ":" + batches + ":" + actions + ":" + ttl);
                return true;
            });
            router.setPlanAudit(line -> { });
        }

        void wireActions() {
            router.setActions(new Providers.Actions() {
                @Override
                public void teleport(String player, double x, double y, double z) {
                    actionLog.add("teleport:" + player);
                }

                @Override
                public int give(String player, String item, int count) {
                    actionLog.add("give:" + player + ":" + item + ":" + count);
                    return count;
                }

                @Override
                public void message(String player, String message) {
                    actionLog.add("message:" + player);
                }

                @Override
                public void time(long ticks) {
                    actionLog.add("time:" + ticks);
                }

                @Override
                public void weather(String weather, Integer durationSeconds) {
                    actionLog.add("weather:" + weather);
                }

                @Override
                public void sound(String sound, String player, double[] pos) {
                    actionLog.add("sound:" + sound);
                }
            }, true);
        }

        JsonNode ok(String tool, String json) throws Exception {
            ToolRouter.Result r = router.handle(tool, MAPPER.readTree(json));
            if (!r.ok()) throw new AssertionError(tool + " failed: " + r.error() + " [" + r.code() + "]");
            return r.body();
        }

        ToolRouter.Result err(String tool, String json) throws Exception {
            return router.handle(tool, MAPPER.readTree(json));
        }

        String start(String name, int x) throws Exception {
            return start(name, x, "");
        }

        String start(String name, int x, String requester) throws Exception {
            String req = requester.isEmpty() ? "" : ",\"requester\":\"" + requester + "\"";
            return ok("session_start", "{\"name\":\"" + name + "\",\"origin\":[" + x + ",64,0],\"rotation\":0,"
                + "\"extent\":{\"dx\":8,\"dy\":4,\"dz\":8}" + req + "}").path("id").asText();
        }

        String plan(String sid, String extra) throws Exception {
            JsonNode out = ok("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"build a hut\","
                + "\"requester\":\"Alice\"," + extra + "}");
            return out.path("plan_id").asText();
        }
    }

    @Test
    void sessionStartAskeverytimeRequiresAnOnlineRequester() throws Exception {
        Harness h = new Harness();
        h.router.setAccessMode(AccessMode.ASK_EVERY_TIME);

        ToolRouter.Result missing = h.err("session_start", "{\"name\":\"a\",\"origin\":[0,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":8,\"dy\":4,\"dz\":8}}");
        assertEquals("requester_required", missing.code());

        ToolRouter.Result unknown = h.err("session_start", "{\"name\":\"a\",\"origin\":[0,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":8,\"dy\":4,\"dz\":8},\"requester\":\"bad name!\"}");
        assertEquals("requester_unknown", unknown.code());

        ToolRouter.Result offline = h.err("session_start", "{\"name\":\"a\",\"origin\":[0,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":8,\"dy\":4,\"dz\":8},\"requester\":\"Ghost\"}");
        assertEquals("requester_offline", offline.code());

        JsonNode ok = h.ok("session_start", "{\"name\":\"a\",\"origin\":[0,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":8,\"dy\":4,\"dz\":8},\"requester\":\"alice\"}");
        assertEquals("alice", ok.path("requester").asText());
        assertTrue(ok.path("capabilities").path("plan_approval").asBoolean());
    }

    @Test
    void pendingPlanPromptsRequesterAndExecutesOnlyOnApprove() throws Exception {
        Harness h = new Harness();
        h.router.setAccessMode(AccessMode.ASK_EVERY_TIME);
        String sid = h.start("plan-approve", 0, "Alice");

        JsonNode pending = h.ok("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"two blocks\","
            + "\"ops\":[{\"op\":\"set_block\",\"pos\":[0,64,0],\"block\":\"minecraft:stone\"},"
            + "{\"op\":\"fill_box\",\"box\":{\"min\":[0,64,1],\"max\":[1,64,1]},\"block\":\"minecraft:oak_planks\"}]}");
        assertEquals("pending", pending.path("status").asText());
        assertEquals(120, pending.path("expires_in_s").asInt());
        assertEquals(2, pending.path("ops_total").asInt());
        assertTrue(pending.path("prompt_sent").asBoolean());
        assertEquals(1, h.prompts.size());
        assertTrue(h.prompts.get(0).startsWith("Alice:1:0:120"));
        String planId = pending.path("plan_id").asText();

        assertEquals("needs_plan", h.err("set_block",
            "{\"session_id\":\"" + sid + "\",\"pos\":[1,64,1],\"block\":\"minecraft:stone\"}").code());
        assertEquals(0, h.journal.depth(sid));

        JsonNode status = h.ok("plan_status", "{\"plan_id\":\"" + planId + "\"}");
        assertEquals("pending", status.path("status").asText());
        assertEquals(0, status.path("executed").asInt());
        assertFalse(status.has("ops"), "plan_status must not echo payloads");

        ToolRouter.Result decided = h.router.approvePlan(planId, "Alice", false);
        assertTrue(decided.ok(), decided.error());
        JsonNode done = decided.body();
        assertEquals("executed", done.path("status").asText());
        assertEquals(2, done.path("executed").asInt());
        assertEquals(0, done.path("remaining").asInt());
        assertEquals(2, h.journal.all(sid).size());
        h.router.drain(sid);
        assertEquals("applied", h.journal.all(sid).get(0).state());

        assertEquals("plan_not_pending", h.router.approvePlan(planId, "Alice", false).code());
        assertEquals("executed", h.ok("plan_status", "{\"plan_id\":\"" + planId + "\"}").path("status").asText());
    }

    @Test
    void denyCancelsAndTtlExpiresLazily() throws Exception {
        Harness h = new Harness();
        h.router.setAccessMode(AccessMode.ASK_EVERY_TIME);
        String sid = h.start("plan-deny", 0, "Alice");

        String deniedId = h.plan(sid, "\"ops\":[{\"op\":\"set_block\",\"pos\":[0,64,0],\"block\":\"minecraft:stone\"}]");
        ToolRouter.Result denied = h.router.denyPlan(deniedId, "Alice", false);
        assertTrue(denied.ok());
        assertEquals("denied", denied.body().path("status").asText());
        assertEquals(0, h.journal.depth(sid));
        assertEquals(0, h.journal.all(sid).size());

        String expiringId = h.plan(sid, "\"ops\":[{\"op\":\"set_block\",\"pos\":[0,64,0],\"block\":\"minecraft:dirt\"}]");
        h.clock.addAndGet(PlanRegistry.TTL_MS + 1);
        JsonNode expired = h.ok("plan_status", "{\"plan_id\":\"" + expiringId + "\"}");
        assertEquals("expired", expired.path("status").asText());
        assertEquals("plan_expired", h.router.approvePlan(expiringId, "Alice", false).code());
        assertTrue(h.router.denyPlan(expiringId, "Alice", false).code().equals("plan_expired"));
    }

    @Test
    void onlyRequesterOrOpMayDecide() throws Exception {
        Harness h = new Harness();
        h.router.setAccessMode(AccessMode.ASK_EVERY_TIME);
        String sid = h.start("plan-forbid", 0, "Alice");
        String planId = h.plan(sid, "\"ops\":[{\"op\":\"set_block\",\"pos\":[0,64,0],\"block\":\"minecraft:stone\"}]");

        assertEquals("plan_forbidden", h.router.approvePlan(planId, "Bob", false).code());
        assertEquals("plan_forbidden", h.router.denyPlan(planId, "Bob", false).code());
        assertEquals("plan_not_found", h.router.approvePlan("missing-plan", "Alice", false).code());
        assertTrue(h.router.approvePlan(planId, "Moderator", true).ok(), "ops may decide any plan");
        assertEquals("executed", h.ok("plan_status", "{\"plan_id\":\"" + planId + "\"}").path("status").asText());
    }

    @Test
    void submitPlanRequesterErrors() throws Exception {
        Harness h = new Harness();
        h.router.setAccessMode(AccessMode.ASK_EVERY_TIME);
        String sid = h.start("plan-requester", 0, "Alice");

        ToolRouter.Result offline = h.err("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"x\","
            + "\"requester\":\"Ghost\",\"ops\":[{\"op\":\"set_block\",\"pos\":[0,64,0],\"block\":\"minecraft:stone\"}]}");
        assertEquals("requester_offline", offline.code());

        ToolRouter.Result unknown = h.err("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"x\","
            + "\"requester\":\"no space\",\"ops\":[{\"op\":\"set_block\",\"pos\":[0,64,0],\"block\":\"minecraft:stone\"}]}");
        assertEquals("requester_unknown", unknown.code());
    }

    @Test
    void autoApproveExecutesImmediatelyWithBatchesThenActions() throws Exception {
        Harness h = new Harness();
        h.wireActions();
        h.router.setAccessMode(AccessMode.AUTO_APPROVE);
        String sid = h.start("plan-auto", 0, "Alice");

        JsonNode out = h.ok("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"auto build\","
            + "\"ops_batches\":[[{\"op\":\"set_block\",\"pos\":[0,64,0],\"block\":\"minecraft:stone\"}],"
            + "[{\"op\":\"set_block\",\"pos\":[1,64,0],\"block\":\"minecraft:stone\"},"
            + "{\"op\":\"fill_box\",\"box\":{\"min\":[0,64,1],\"max\":[1,64,1]},\"block\":\"minecraft:dirt\"}]],"
            + "\"actions\":[{\"tool\":\"set_time\",\"args\":{\"time\":\"night\"}},"
            + "{\"tool\":\"send_message\",\"args\":{\"player\":\"Alice\",\"message\":\"done\"}}]}");
        assertEquals("executed", out.path("status").asText());
        assertEquals(3, out.path("executed").asInt());
        assertEquals(0, out.path("remaining").asInt());
        assertEquals(2, out.path("batches").asInt());
        assertEquals(2, out.path("actions_executed").asInt());
        assertEquals(List.of("time:13000", "message:Alice"), h.actionLog);
        assertEquals(3, h.journal.all(sid).size());
    }

    @Test
    void executionStopsAtFirstErrorAndReportsCounts() throws Exception {
        Harness h = new Harness();
        h.router.setAccessMode(AccessMode.AUTO_APPROVE);
        String sid = h.start("plan-fail", 0, "Alice");

        JsonNode out = h.ok("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"denied mid-batch\","
            + "\"ops_batches\":[[{\"op\":\"set_block\",\"pos\":[0,64,0],\"block\":\"minecraft:stone\"},"
            + "{\"op\":\"set_block\",\"pos\":[1,64,0],\"block\":\"minecraft:command_block\"},"
            + "{\"op\":\"set_block\",\"pos\":[2,64,0],\"block\":\"minecraft:dirt\"}],"
            + "[{\"op\":\"set_block\",\"pos\":[3,64,0],\"block\":\"minecraft:stone\"}]]}");
        assertEquals("failed", out.path("status").asText());
        assertEquals(1, out.path("executed").asInt());
        assertEquals(1, out.path("error_index").asInt());
        assertEquals(3, out.path("remaining").asInt());
        assertTrue(out.path("first_error").asText().contains("denied_block"));
        assertEquals(1, h.journal.all(sid).size(), "later batches must not be journaled");
    }

    @Test
    void actionFailureAfterOpsMarksPlanFailed() throws Exception {
        Harness h = new Harness();
        h.router.setActions(new Providers.Actions() {
            @Override public void teleport(String player, double x, double y, double z) {
                throw new ActionError("unknown_player", "player " + player + " is not online");
            }
            @Override public int give(String player, String item, int count) { return count; }
            @Override public void message(String player, String message) { }
            @Override public void time(long ticks) { }
            @Override public void weather(String weather, Integer durationSeconds) { }
            @Override public void sound(String sound, String player, double[] pos) { }
        }, true);
        h.router.setAccessMode(AccessMode.AUTO_APPROVE);
        String sid = h.start("plan-action-fail", 0, "Alice");

        JsonNode out = h.ok("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"action fails\","
            + "\"ops\":[{\"op\":\"set_block\",\"pos\":[0,64,0],\"block\":\"minecraft:stone\"}],"
            + "\"actions\":[{\"tool\":\"teleport_player\",\"args\":{\"player\":\"Ghost\",\"pos\":[0,64,0]}}]}");
        assertEquals("failed", out.path("status").asText());
        assertEquals(1, out.path("executed").asInt());
        assertEquals(0, out.path("actions_executed").asInt());
        assertTrue(out.path("first_error").asText().contains("action[0]"));
        assertTrue(out.path("first_error").asText().contains("unknown_player"));
        assertEquals(1, h.journal.all(sid).size(), "ops before the failing action stay journaled");
    }

    @Test
    void fullAccessPlanExecutesImmediatelyAndBypassesGate() throws Exception {
        Harness h = new Harness();
        h.wireActions();
        h.router.setAccessMode(AccessMode.FULL_ACCESS);
        String sid = h.start("plan-full", 0, "");
        JsonNode out = h.ok("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"direct ok\","
            + "\"actions\":[{\"tool\":\"set_weather\",\"args\":{\"weather\":\"rain\"}}]}");
        assertEquals("executed", out.path("status").asText());
        assertEquals(0, out.path("executed").asInt());
        assertEquals(1, out.path("actions_executed").asInt());
        assertEquals(List.of("weather:rain"), h.actionLog);
    }

    @Test
    void planLimitsOnePendingAndSixteenTotal() throws Exception {
        Harness h = new Harness();
        h.router.setAccessMode(AccessMode.ASK_EVERY_TIME);
        String sid = h.start("plan-limits", 0, "Alice");

        String first = h.plan(sid, "\"ops\":[{\"op\":\"set_block\",\"pos\":[0,64,0],\"block\":\"minecraft:stone\"}]");
        ToolRouter.Result second = h.err("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"second\","
            + "\"requester\":\"Alice\",\"ops\":[{\"op\":\"set_block\",\"pos\":[1,64,0],\"block\":\"minecraft:stone\"}]}");
        assertEquals("pending_plan_exists", second.code());
        assertTrue(h.router.denyPlan(first, "Alice", false).ok());

        for (int i = 1; i < PlanRegistry.MAX_PLANS_PER_SESSION; i++) {
            String id = h.plan(sid, "\"ops\":[{\"op\":\"set_block\",\"pos\":[0,64,0],\"block\":\"minecraft:stone\"}]");
            assertTrue(h.router.denyPlan(id, "Alice", false).ok());
        }
        ToolRouter.Result over = h.err("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"too many\","
            + "\"requester\":\"Alice\",\"ops\":[{\"op\":\"set_block\",\"pos\":[0,64,0],\"block\":\"minecraft:stone\"}]}");
        assertEquals("plan_limit", over.code());
    }

    @Test
    void sessionEndClearsPlans() throws Exception {
        Harness h = new Harness();
        h.router.setAccessMode(AccessMode.ASK_EVERY_TIME);
        String sid = h.start("plan-end", 0, "Alice");
        String planId = h.plan(sid, "\"ops\":[{\"op\":\"set_block\",\"pos\":[0,64,0],\"block\":\"minecraft:stone\"}]");
        h.ok("session_end", "{\"session_id\":\"" + sid + "\",\"keep_blocks\":true}");
        assertEquals("plan_not_found", h.err("plan_status", "{\"plan_id\":\"" + planId + "\"}").code());
        assertFalse(h.router.hasPendingRequester("Alice"));
    }

    @Test
    void schemaValidationForPlanPayloads() throws Exception {
        Harness h = new Harness();
        h.router.setAccessMode(AccessMode.AUTO_APPROVE);
        String sid = h.start("plan-schema", 0, "");
        assertEquals("schema", h.err("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"\"}").code());
        assertEquals("schema", h.err("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"x\"}").code());
        assertEquals("schema", h.err("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"x\","
            + "\"ops\":[{\"op\":\"send_message\",\"player\":\"Alice\",\"message\":\"hi\"}]}").code());
        assertEquals("schema", h.err("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"x\","
            + "\"ops\":[],\"actions\":[]}").code());
        assertEquals("schema", h.err("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"x\","
            + "\"actions\":[{\"tool\":\"nope\",\"args\":{}}]}").code());
        assertEquals("schema", h.err("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"x\","
            + "\"actions\":[{\"tool\":\"teleport_player\",\"args\":{\"player\":\"Alice\"}}]}").code());
        assertNull(h.router.approvePlan("unknown", "Alice", true).body(), "failing decisions carry no body");
    }
}
