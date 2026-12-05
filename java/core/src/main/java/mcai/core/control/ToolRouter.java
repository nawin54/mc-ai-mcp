package mcai.core.control;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import mcai.core.Bounds;
import mcai.core.Rotation;

/**
 * 14-tool router with layer-1 guardrails — parity with the TS handlers.
 * Mutating tools enqueue into the OpJournal and kick a drainer; execution
 * (and acks) happen on the world thread via {@link Applier}.
 */
public final class ToolRouter {
    public static final ObjectMapper MAPPER = new ObjectMapper();

    public record Result(boolean ok, JsonNode body, String error, String code) {
        public static Result ok(JsonNode body) { return new Result(true, body, null, null); }
        public static Result err(String code, String message) { return new Result(false, null, message, code); }
    }

    /** Applies one op on the world thread and acks the journal. */
    public interface Applier {
        void apply(String sessionId, OpJournal.JOp op, SessionRegistry.Session session);
    }

    /** Kicks a drain (plugin: schedule a tick task; tests: run inline). */
    public interface Drainer {
        void kick(String sessionId);
    }

    /** Heightmap of the current world over the session extent. */
    public interface HeightmapProvider {
        List<String> heightmap(SessionRegistry.Session session);
    }

    private final SessionRegistry sessions;
    private final OpJournal journal;
    private final Applier applier;
    private final Drainer drainer;
    private final HeightmapProvider heightmap;
    private final LongSupplier clock;
    private final int fineEditMaxCalls;
    private final long bulkOpsPerCall;
    private final Map<String, Integer> fineEditUsed = new HashMap<>();
    private final Set<String> templates = new HashSet<>();

    public ToolRouter(SessionRegistry sessions, OpJournal journal, Applier applier, Drainer drainer,
                      HeightmapProvider heightmap, LongSupplier clock, int fineEditMaxCalls, long bulkOpsPerCall) {
        this.sessions = sessions;
        this.journal = journal;
        this.applier = applier;
        this.drainer = drainer;
        this.heightmap = heightmap;
        this.clock = clock;
        this.fineEditMaxCalls = fineEditMaxCalls;
        this.bulkOpsPerCall = bulkOpsPerCall;
    }

    public Set<String> templates() {
        return Set.copyOf(templates);
    }

    public Result handle(String tool, JsonNode args) {
        try {
            return switch (tool) {
                case "session_start" -> sessionStart(args);
                case "session_end" -> sessionEnd(args);
                case "get_status" -> getStatus(args);
                case "get_heightmap" -> getHeightmap(args, false);
                case "capture_view" -> getHeightmap(args, true);
                case "queue_control" -> queueControl(args);
                case "list_templates" -> listTemplates();
                case "fill_box", "set_block", "clone_region", "paste_template", "save_template", "clear_foundation", "undo_last"
                    -> mutate(tool, args);
                default -> Result.err("unknown_tool", "unknown tool");
            };
        } catch (RuntimeException e) {
            return Result.err("internal", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    private Result sessionStart(JsonNode a) {
        JsonNode origin = a.path("origin");
        if (!origin.isArray() || origin.size() != 3) return Result.err("schema", "origin must be [x,y,z]");
        JsonNode extent = a.path("extent");
        int dx = extent.path("dx").asInt(0);
        int dy = extent.path("dy").asInt(0);
        int dz = extent.path("dz").asInt(0);
        if (dx <= 0 || dy <= 0 || dz <= 0) return Result.err("schema", "extent must be positive");
        int rotation = a.path("rotation").asInt(0);
        try {
            SessionRegistry.Session s = sessions.start(new SessionRegistry.StartInput(
                a.path("name").asText("session"), a.path("adapter_id").asText("paper-1"),
                origin.get(0).asInt(), origin.get(1).asInt(), origin.get(2).asInt(), Rotation.of(rotation),
                dx, dy, dz, a.path("fine_edit").asBoolean(false), clock.getAsLong()));
            ObjectNode out = MAPPER.createObjectNode();
            out.put("id", s.id());
            out.put("name", s.name());
            out.put("adapterId", s.adapterId());
            ObjectNode caps = out.putObject("capabilities");
            caps.put("topdown_png", false);
            caps.put("native_templates", false);
            out.putObject("budget").put("fineEditMaxCalls", fineEditMaxCalls).put("bulkOpsPerCall", bulkOpsPerCall);
            return Result.ok(out);
        } catch (IllegalStateException e) {
            return Result.err(e.getMessage().contains("overlap") ? "session_overlap" : "out_of_extent", e.getMessage());
        }
    }

    private Result sessionEnd(JsonNode a) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        journal.cancelAll(s.id());
        sessions.end(s.id());
        ObjectNode out = MAPPER.createObjectNode();
        out.put("id", s.id());
        out.put("reverted", !a.path("keep_blocks").asBoolean(true));
        return Result.ok(out);
    }

    private Result getStatus(JsonNode a) {
        sessions.expireStale(clock.getAsLong());
        ObjectNode out = MAPPER.createObjectNode();
        ArrayNode list = out.putArray("sessions");
        ArrayNode queue = out.putArray("queue");
        for (SessionRegistry.Session s : sessions.list()) {
            ObjectNode n = list.addObject();
            n.put("id", s.id());
            n.put("name", s.name());
            n.put("adapterId", s.adapterId());
            queue.addObject().put("session_id", s.id()).put("depth", journal.depth(s.id()));
        }
        out.putArray("adapters").addObject().put("adapterId", "embedded").put("online", true);
        return Result.ok(out);
    }

    private Result getHeightmap(JsonNode a, boolean captureView) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        List<String> lines = heightmap.heightmap(s);
        ObjectNode out = MAPPER.createObjectNode();
        ArrayNode arr = out.putArray("lines");
        lines.forEach(arr::add);
        if (captureView) {
            String mode = a.path("mode").asText("heightmap");
            out.put("mode", mode.equals("ir") ? "ir" : "heightmap");
            if (mode.equals("topdown_png")) out.put("fallback", "topdown_png unsupported; returned heightmap");
        }
        return Result.ok(out);
    }

    private Result queueControl(JsonNode a) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        String action = a.path("action").asText("");
        if (action.equals("cancel")) journal.cancelAll(s.id());
        if (!action.equals("pause") && !action.equals("resume") && !action.equals("cancel")) {
            return Result.err("schema", "action must be pause|resume|cancel");
        }
        return Result.ok(MAPPER.createObjectNode().put("state", action));
    }

    private Result listTemplates() {
        ObjectNode out = MAPPER.createObjectNode();
        ArrayNode arr = out.putArray("templates");
        templates.forEach(arr::add);
        return Result.ok(out);
    }

    private Result mutate(String tool, JsonNode a) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        sessions.expireStale(clock.getAsLong());

        Bounds box = boundsOf(a);
        if (box != null && !sessions.contains(s, box)) {
            return Result.err("out_of_extent", "box outside session extent");
        }
        if (box != null && box.volume() > bulkOpsPerCall) {
            return Result.err("op_too_large", "op too large; split the call");
        }
        if (tool.equals("set_block")) {
            int used = fineEditUsed.getOrDefault(s.id(), 0);
            if (used >= fineEditMaxCalls) return Result.err("fine_edit_quota", "fine-edit quota exhausted; use bulk tools");
            fineEditUsed.put(s.id(), used + 1);
        }
        if (tool.equals("paste_template")) {
            String name = a.path("template").asText("");
            if (!templates.contains(name)) return Result.err("unknown_template", "unknown template");
        }
        if (tool.equals("save_template")) {
            String name = a.path("name").asText("");
            if (!name.matches("[a-z0-9_-]+")) return Result.err("schema", "invalid template name");
            templates.add(name);
        }
        OpJournal.JOp op = journal.enqueue(s.id(), tool, a);
        drainer.kick(s.id());
        ObjectNode out = MAPPER.createObjectNode();
        out.put("ticket_id", s.id() + ":" + op.seq());
        out.put("seq", op.seq());
        return Result.ok(out);
    }

    public void drain(String sessionId) {
        SessionRegistry.Session s;
        try {
            s = sessions.get(sessionId);
        } catch (RuntimeException e) {
            journal.cancelAll(sessionId);
            return;
        }
        for (OpJournal.JOp op : journal.queued(sessionId)) {
            applier.apply(sessionId, op, s);
        }
    }

    private Bounds boundsOf(JsonNode a) {
        JsonNode box = a.has("box") ? a.get("box") : a.has("region") ? a.get("region") : a.get("src");
        if (box == null || !box.isObject()) return null;
        JsonNode min = box.path("min");
        JsonNode max = box.path("max");
        if (!min.isArray() || !max.isArray()) return null;
        return Bounds.ofCorners(min.get(0).asInt(), min.get(1).asInt(), min.get(2).asInt(),
            max.get(0).asInt(), max.get(1).asInt(), max.get(2).asInt());
    }

    private SessionRegistry.Session session(JsonNode a) {
        String id = a.path("session_id").asText("");
        if (id.isEmpty()) return null;
        try {
            SessionRegistry.Session s = sessions.get(id);
            return "active".equals(s.state()) ? s : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
