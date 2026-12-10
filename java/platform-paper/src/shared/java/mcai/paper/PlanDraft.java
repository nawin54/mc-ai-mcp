package mcai.paper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Direct-AI plan parsing + preview summary for the approval gate (T-078).
 * Pure logic (no Bukkit) so the summary and flow stay unit-testable; the LLM
 * prompt and tool allowlist mirror PlanService so both modes behave the same.
 */
public final class PlanDraft {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Same allowlist as PlanService: direct-AI plans may only use these tools. */
    public static final Set<String> ALLOWED = Set.of(
        "fill_box", "set_block", "clone_region", "paste_template",
        "clear_foundation", "save_template", "undo_last", "queue_control");

    private static final Set<String> ENTITY_TOOLS = Set.of(
        "spawn_armor_stand", "spawn_display", "spawn_item_frame", "summon_mob");

    public record Step(String tool, ObjectNode args) {}

    /** steps = allowed ops ready to route; disallowed/entityOps = rejected at parse. */
    public record Draft(List<Step> steps, int disallowed, int entityOps) {}

    public record PaletteEntry(String block, int count) {}

    public record Summary(int ops, int[] min, int[] max, List<PaletteEntry> palette, int entityOps) {
        public boolean hasBox() {
            return min != null;
        }
    }

    private PlanDraft() {}

    public static String systemPrompt(int maxOps) {
        return mcai.core.ai.PlanService.SYSTEM_PROMPT.formatted(maxOps);
    }

    public static String userPrompt(String prompt, int x, int y, int z, int dx, int dy, int dz) {
        return "Session extent: origin=" + x + "," + y + "," + z
            + " size=" + dx + "x" + dy + "x" + dz
            + "\nBuild request: " + prompt;
    }

    /** Parses the LLM reply; throws IllegalStateException(plan_parse|plan_too_large) like PlanService. */
    public static Draft parse(String reply, int maxOps) {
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
        List<Step> steps = new ArrayList<>();
        int disallowed = 0;
        int entityOps = 0;
        for (JsonNode op : ops) {
            String tool = op.path("tool").asText("");
            if (!ALLOWED.contains(tool)) {
                disallowed++;
                if (ENTITY_TOOLS.contains(tool)) entityOps++;
                continue;
            }
            ObjectNode args = op.path("arguments").isObject()
                ? (ObjectNode) op.path("arguments").deepCopy()
                : MAPPER.createObjectNode();
            steps.add(new Step(tool, args));
        }
        return new Draft(steps, disallowed, entityOps);
    }

    public static Summary summarize(List<Step> steps, int entityOps) {
        int[] min = null;
        int[] max = null;
        Map<String, Integer> palette = new LinkedHashMap<>();
        for (Step step : steps) {
            JsonNode a = step.args();
            int[] stepMin = null;
            int[] stepMax = null;
            switch (step.tool()) {
                case "fill_box" -> {
                    JsonNode box = a.path("box");
                    stepMin = point(box.path("min"));
                    stepMax = point(box.path("max"));
                    countBlock(palette, a);
                }
                case "set_block" -> {
                    int[] pos = point(a.path("pos"));
                    stepMin = pos;
                    stepMax = pos;
                    countBlock(palette, a);
                }
                case "clone_region" -> {
                    JsonNode src = a.path("src");
                    JsonNode srcMin = src.path("min");
                    JsonNode srcMax = src.path("max");
                    int[] dst = point(a.path("dst"));
                    stepMin = point(srcMin);
                    stepMax = point(srcMax);
                    if (dst != null && stepMax != null && stepMin != null) {
                        stepMax = new int[]{
                            dst[0] + (stepMax[0] - stepMin[0]),
                            dst[1] + (stepMax[1] - stepMin[1]),
                            dst[2] + (stepMax[2] - stepMin[2])};
                        stepMin = new int[]{Math.min(stepMin[0], dst[0]),
                            Math.min(stepMin[1], dst[1]), Math.min(stepMin[2], dst[2])};
                    }
                }
                case "paste_template" -> {
                    int[] anchor = point(a.path("anchor"));
                    stepMin = anchor;
                    stepMax = anchor;
                }
                case "clear_foundation", "save_template" -> {
                    JsonNode region = a.path("region");
                    stepMin = point(region.path("min"));
                    stepMax = point(region.path("max"));
                }
                default -> { }
            }
            if (stepMin != null && stepMax != null) {
                min = unionMin(min, stepMin);
                max = unionMax(max, stepMax);
            }
        }
        List<PaletteEntry> top = new ArrayList<>();
        palette.entrySet().stream()
            .sorted(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
                .thenComparing(Map.Entry::getKey))
            .limit(5)
            .forEach(e -> top.add(new PaletteEntry(e.getKey(), e.getValue())));
        return new Summary(steps.size(), min, max, top, entityOps);
    }

    /** Chat lines for the preview (no buttons; caller adds Accept/Cancel UX). */
    public static List<String> previewLines(Summary s) {
        List<String> lines = new ArrayList<>();
        StringBuilder head = new StringBuilder("mc-ai-mcp: plan ready - ").append(s.ops()).append(" ops");
        if (s.hasBox()) {
            head.append(" - bbox ").append(join(s.min())).append("..").append(join(s.max()))
                .append(" (").append(s.max()[0] - s.min()[0] + 1).append("x")
                .append(s.max()[1] - s.min()[1] + 1).append("x")
                .append(s.max()[2] - s.min()[2] + 1).append(")");
        }
        lines.add(head.toString());
        if (!s.palette().isEmpty()) {
            StringBuilder p = new StringBuilder("mc-ai-mcp: palette: ");
            for (int i = 0; i < s.palette().size(); i++) {
                if (i > 0) p.append(", ");
                p.append(s.palette().get(i).block()).append(" x").append(s.palette().get(i).count());
            }
            lines.add(p.toString());
        }
        if (s.entityOps() > 0) {
            lines.add("mc-ai-mcp: spawn ops: " + s.entityOps()
                + " (not allowed in direct-AI plans - will be rejected)");
        }
        return lines;
    }

    private static void countBlock(Map<String, Integer> palette, JsonNode a) {
        String block = a.path("block").asText("");
        if (block.isEmpty()) block = a.path("material").asText("");
        if (!block.isEmpty()) palette.merge(block, 1, Integer::sum);
    }

    private static int[] point(JsonNode arr) {
        if (arr == null || !arr.isArray() || arr.size() != 3) return null;
        return new int[]{arr.get(0).asInt(), arr.get(1).asInt(), arr.get(2).asInt()};
    }

    private static int[] unionMin(int[] min, int[] p) {
        if (min == null) return p.clone();
        return new int[]{Math.min(min[0], p[0]), Math.min(min[1], p[1]), Math.min(min[2], p[2])};
    }

    private static int[] unionMax(int[] max, int[] p) {
        if (max == null) return p.clone();
        return new int[]{Math.max(max[0], p[0]), Math.max(max[1], p[1]), Math.max(max[2], p[2])};
    }

    private static String join(int[] p) {
        return p[0] + "," + p[1] + "," + p[2];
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
