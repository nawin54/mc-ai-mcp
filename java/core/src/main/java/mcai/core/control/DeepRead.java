package mcai.core.control;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Shared deep-read algorithms for scan_region/get_block/verify_plan. The source
 * returns the platform block string ("id[state=value,...]" or bare id, null for
 * unloaded air); adapters wrap {@link Providers.Deep} around their world thread.
 */
public final class DeepRead {
    public static final int MISMATCH_LIMIT = 10;
    /** find_blocks position cap per call. */
    public static final int FIND_LIMIT = 256;
    /** get_entities row cap per call. */
    public static final int ENTITY_LIMIT = 256;
    /** get_biome reply carries the top-N biome counts. */
    public static final int BIOME_TOP = 3;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private DeepRead() {}

    /** Raw block lookup returning "minecraft:id[states]" (or just the id). */
    public interface Source {
        String blockStringAt(int x, int y, int z);
    }

    /** One non-player entity row for get_entities replies. */
    public record EntityRow(String type, String uuid, int x, int y, int z) {}

    public static ObjectNode scan(Source src, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                  boolean palette, boolean height) {
        Map<String, Integer> counts = new HashMap<>();
        Integer topMin = null;
        Integer topMax = null;
        boolean water = false;
        boolean lava = false;
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                Integer top = null;
                for (int y = maxY; y >= minY; y--) {
                    String id = idOf(src.blockStringAt(x, y, z));
                    if (palette && !isAir(id)) {
                        counts.merge(id, 1, Integer::sum);
                        water |= id.contains("water");
                        lava |= id.contains("lava");
                    }
                    if (top == null && !isAir(id)) {
                        top = y;
                        if (!palette) {
                            water |= id.contains("water");
                            lava |= id.contains("lava");
                        }
                    }
                    if (!palette && top != null) break;
                }
                if (top != null) {
                    topMin = topMin == null ? top : Math.min(topMin, top);
                    topMax = topMax == null ? top : Math.max(topMax, top);
                }
            }
        }
        ObjectNode out = MAPPER.createObjectNode();
        if (palette) {
            List<Map.Entry<String, Integer>> entries = new ArrayList<>(counts.entrySet());
            entries.sort(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
                .thenComparing(Map.Entry::getKey));
            ArrayNode arr = out.putArray("palette");
            for (int i = 0; i < entries.size() && i < 12; i++) {
                ObjectNode e = arr.addObject();
                e.put("id", entries.get(i).getKey());
                e.put("count", entries.get(i).getValue());
            }
        }
        if (height) {
            if (topMin == null) out.putNull("min_y");
            else out.put("min_y", topMin);
            if (topMax == null) out.putNull("max_y");
            else out.put("max_y", topMax);
        }
        out.put("water", water);
        out.put("lava", lava);
        out.put("cells", (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1));
        return out;
    }

    /** {id, states?} for one block; null when the position is air. */
    public static ObjectNode blockJson(Source src, int x, int y, int z) {
        String raw = src.blockStringAt(x, y, z);
        String id = idOf(raw);
        if (raw == null || raw.isEmpty() || isAir(id)) return null;
        ObjectNode out = MAPPER.createObjectNode();
        out.put("id", id);
        int open = raw.indexOf('[');
        int close = raw.lastIndexOf(']');
        if (open >= 0 && close > open) {
            ObjectNode states = out.putObject("states");
            for (String pair : raw.substring(open + 1, close).split(",")) {
                int eq = pair.indexOf('=');
                if (eq > 0) states.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
            }
        }
        return out;
    }

    /** Compares expected cells (id only; states ignored) against the source. */
    public static ObjectNode verify(Source src, JsonNode cells) {
        int checked = 0;
        int mismatchedTotal = 0;
        ArrayNode mismatches = MAPPER.createArrayNode();
        if (cells != null && cells.isArray()) {
            for (JsonNode cell : cells) {
                JsonNode pos = cell.path("pos");
                if (!pos.isArray() || pos.size() != 3) continue;
                int x = pos.get(0).asInt();
                int y = pos.get(1).asInt();
                int z = pos.get(2).asInt();
                String expected = idOf(cell.path("block").asText(""));
                String actual = idOf(src.blockStringAt(x, y, z));
                checked++;
                if (!expected.equals(actual)) {
                    mismatchedTotal++;
                    if (mismatches.size() < MISMATCH_LIMIT) {
                        ObjectNode m = mismatches.addObject();
                        ArrayNode p = m.putArray("pos");
                        p.add(x).add(y).add(z);
                        m.put("expected", expected);
                        m.put("actual", actual);
                    }
                }
            }
        }
        ObjectNode out = MAPPER.createObjectNode();
        out.put("checked", checked);
        out.put("pass", mismatchedTotal == 0);
        out.set("mismatches", mismatches);
        out.put("truncated", mismatchedTotal > mismatches.size());
        out.put("mismatched_total", mismatchedTotal);
        return out;
    }

    /** Matching positions of the requested ids (exact id, states ignored), capped at FIND_LIMIT. */
    public static ObjectNode find(Source src, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                  Collection<String> ids) {
        Set<String> wanted = new HashSet<>();
        for (String id : ids) wanted.add(idOf(id));
        ArrayNode positions = MAPPER.createArrayNode();
        int total = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    String id = idOf(src.blockStringAt(x, y, z));
                    if (!wanted.contains(id)) continue;
                    total++;
                    if (positions.size() < FIND_LIMIT) {
                        ObjectNode entry = positions.addObject();
                        ArrayNode pos = entry.putArray("pos");
                        pos.add(x).add(y).add(z);
                        entry.put("id", id);
                    }
                }
            }
        }
        ObjectNode out = MAPPER.createObjectNode();
        out.set("positions", positions);
        out.put("total", total);
        out.put("truncated", total > positions.size());
        return out;
    }

    /** get_entities reply from rows already capped, plus the true match total. */
    public static ObjectNode entitiesReply(List<EntityRow> rows, int total) {
        ArrayNode arr = MAPPER.createArrayNode();
        for (EntityRow row : rows) {
            ObjectNode e = arr.addObject();
            e.put("type", row.type());
            e.put("uuid", row.uuid());
            ArrayNode pos = e.putArray("pos");
            pos.add(row.x()).add(row.y()).add(row.z());
        }
        ObjectNode out = MAPPER.createObjectNode();
        out.set("entities", arr);
        out.put("total", total);
        out.put("truncated", total > rows.size());
        return out;
    }

    /** get_biome reply: dominant biome plus the top-3 counts and the sample size. */
    public static ObjectNode biomeReply(Map<String, Integer> counts) {
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(counts.entrySet());
        entries.sort(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
            .thenComparing(Map.Entry::getKey));
        ObjectNode out = MAPPER.createObjectNode();
        if (entries.isEmpty()) out.putNull("biome");
        else out.put("biome", entries.get(0).getKey());
        ArrayNode arr = out.putArray("counts");
        int sampled = 0;
        for (Map.Entry<String, Integer> e : entries) {
            sampled += e.getValue();
            if (arr.size() < BIOME_TOP) {
                ObjectNode c = arr.addObject();
                c.put("id", e.getKey());
                c.put("count", e.getValue());
            }
        }
        out.put("sampled", sampled);
        return out;
    }

    /** Namespaced id part of "minecraft:id[states]"; empty/unknown becomes minecraft:air. */
    public static String idOf(String raw) {
        if (raw == null || raw.isEmpty()) return "minecraft:air";
        int i = raw.indexOf('[');
        String id = i < 0 ? raw : raw.substring(0, i);
        if (!id.contains(":")) id = "minecraft:" + id.toLowerCase(Locale.ROOT);
        return id;
    }

    public static boolean isAir(String id) {
        return id.equals("minecraft:air") || id.endsWith("_air");
    }
}
