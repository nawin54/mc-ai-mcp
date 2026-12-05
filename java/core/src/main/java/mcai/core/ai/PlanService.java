package mcai.core.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import mcai.core.control.SessionRegistry;
import mcai.core.control.ToolRouter;

/**
 * Turns a natural-language build prompt into guarded tool calls. The LLM must
 * answer with strict JSON {"ops":[{tool,arguments}]}; every op flows through
 * ToolRouter, so the same layer-1 guardrails apply as with agent-driven calls.
 */
public final class PlanService {
    public static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Set<String> ALLOWED = Set.of(
        "fill_box", "set_block", "clone_region", "paste_template",
        "clear_foundation", "save_template", "undo_last", "queue_control");

    public static final String SYSTEM_PROMPT = String.join("\n",
        "You are a Minecraft structure builder.",
        "Answer with STRICT JSON only, no prose, no code fences:",
        "{\"ops\":[{\"tool\":<name>,\"arguments\":{...}}]}",
        "Allowed tools: fill_box, clone_region, paste_template, clear_foundation, set_block (single blocks only), save_template, queue_control.",
        "Prefer bulk tools. Coordinates are absolute world coordinates; keep every op inside the session extent.",
        "fill_box arguments: {\"box\":{\"min\":[x,y,z],\"max\":[x,y,z]},\"block\":\"minecraft:<id>\"}.",
        "clone_region arguments: {\"src\":{\"min\":[...],\"max\":[...]},\"dst\":[x,y,z]}.",
        "paste_template arguments: {\"template\":\"<name>\",\"anchor\":[x,y,z]}.",
        "clear_foundation arguments: {\"region\":{\"min\":[...],\"max\":[...]},\"depth\":<1-32>}.",
        "set_block arguments: {\"pos\":[x,y,z],\"block\":\"minecraft:<id>\"} (max 16 such ops).",
        "Keep total ops <= %d. Reuse a saved template for repeated modules.");

    public record Rejected(String tool, String error, String code) {}

    public record PlanResult(int ops, List<JsonNode> tickets, List<Rejected> rejected) {
        public boolean ok() {
            return !tickets.isEmpty();
        }
    }

    private final ToolRouter router;
    private final Llm llm;
    private final int maxOps;

    public PlanService(ToolRouter router, Llm llm, int maxOps) {
        this.router = router;
        this.llm = llm;
        this.maxOps = maxOps;
    }

    public PlanResult plan(String prompt, SessionRegistry.Session session) throws Exception {
        String user = "Session extent: origin=" + session.x() + "," + session.y() + "," + session.z()
            + " size=" + session.dx() + "x" + session.dy() + "x" + session.dz()
            + "\nBuild request: " + prompt;
        String reply = llm.complete(SYSTEM_PROMPT.formatted(maxOps), user);
        JsonNode plan = parseOps(reply);

        List<JsonNode> tickets = new ArrayList<>();
        List<Rejected> rejected = new ArrayList<>();
        for (JsonNode op : plan.path("ops")) {
            String tool = op.path("tool").asText("");
            if (!ALLOWED.contains(tool)) {
                rejected.add(new Rejected(tool, "tool not allowed for direct-AI plans", "tool_not_allowed"));
                continue;
            }
            ObjectNode args = op.path("arguments").isObject()
                ? (ObjectNode) op.path("arguments").deepCopy()
                : MAPPER.createObjectNode();
            args.put("session_id", session.id());
            ToolRouter.Result r = router.handle(tool, args);
            if (r.ok()) tickets.add(r.body());
            else rejected.add(new Rejected(tool, r.error(), r.code()));
        }
        return new PlanResult(tickets.size() + rejected.size(), tickets, rejected);
    }

    private JsonNode parseOps(String reply) throws IllegalStateException {
        String text = stripFences(reply);
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) throw new IllegalStateException("plan_parse");
        JsonNode node;
        try {
            node = MAPPER.readTree(text.substring(start, end + 1));
        } catch (Exception e) {
            throw new IllegalStateException("plan_parse");
        }
        JsonNode ops = node.path("ops");
        if (!ops.isArray()) throw new IllegalStateException("plan_parse");
        if (ops.size() > maxOps) throw new IllegalStateException("plan_too_large");
        return node;
    }

    private static String stripFences(String reply) {
        String text = reply.trim();
        if (text.startsWith("```")) {
            int firstNewline = text.indexOf('\n');
            text = firstNewline >= 0 ? text.substring(firstNewline + 1) : text;
            int fence = text.lastIndexOf("```");
            if (fence >= 0) text = text.substring(0, fence);
        }
        return text;
    }
}
