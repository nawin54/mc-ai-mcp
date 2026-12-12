package mcai.paper;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;

/**
 * Live block-state registry for Paper (list_block_states + edit_block_states
 * validation). Bukkit exposes no generic property API, so the catalog comes
 * from the live server via CraftBlockData#getState() and NMS StateHolder /
 * Property method-name reflection (soft-fail on unknown server builds).
 *
 * The bounding/serialization half is kept pure so it stays unit-testable
 * without a server; only {@link #describe(String)} needs Bukkit registries.
 */
final class PaperBlockStates {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    static final int PROPERTY_LIMIT = 32;
    static final int VALUE_LIMIT = 64;
    private static final int CACHE_MAX = 256;
    private static final Map<String, ObjectNode> CACHE =
        new LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, ObjectNode> eldest) {
                return size() > CACHE_MAX;
            }
        };

    private PaperBlockStates() {}

    /** One property and its allowed values (already lower-cased). */
    record Prop(String name, List<String> values) {}

    /**
     * Valid properties/values for a block id, or null when the id is not a
     * block or the live registry cannot answer. Cached per block id.
     */
    static ObjectNode describe(String blockId) {
        String key = blockId == null ? "" : blockId.trim().toLowerCase(Locale.ROOT);
        if (key.isEmpty()) return null;
        synchronized (CACHE) {
            ObjectNode cached = CACHE.get(key);
            if (cached != null) return cached;
        }
        try {
            Material material = Material.matchMaterial(key);
            if (material == null || !material.isBlock()) return null;
            BlockData data = material.createBlockData();
            Object nmsState = data.getClass().getMethod("getState").invoke(data);
            Object rawProps = nmsState.getClass().getMethod("getProperties").invoke(nmsState);
            Iterable<?> propObjects = rawProps instanceof java.util.Map<?, ?> map
                ? map.keySet()
                : (Iterable<?>) rawProps;
            List<Prop> props = new ArrayList<>();
            for (Object prop : propObjects) {
                String name = String.valueOf(prop.getClass().getMethod("getName").invoke(prop))
                    .toLowerCase(Locale.ROOT);
                Object rawValues = prop.getClass().getMethod("getPossibleValues").invoke(prop);
                Method valueName = null;
                try {
                    valueName = prop.getClass().getMethod("getName", Comparable.class);
                } catch (NoSuchMethodException ignored) {
                    // older builds: fall back to toString below
                }
                List<String> values = new ArrayList<>();
                for (Object v : (Iterable<?>) rawValues) {
                    String text = valueName != null
                        ? String.valueOf(valueName.invoke(prop, v))
                        : String.valueOf(v);
                    values.add(text.toLowerCase(Locale.ROOT));
                }
                props.add(new Prop(name, values));
            }
            String canonical = key.contains(":") ? key : "minecraft:" + key;
            ObjectNode out = toJson(canonical, props);
            synchronized (CACHE) {
                CACHE.put(key, out);
            }
            return out;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    /** Bounded {block, properties:[{name,values}], value_limit} reply (properties sorted). */
    static ObjectNode toJson(String block, List<Prop> props) {
        List<Prop> sorted = new ArrayList<>(props);
        sorted.sort(Comparator.comparing(Prop::name));
        ObjectNode out = MAPPER.createObjectNode();
        out.put("block", block);
        out.put("value_limit", VALUE_LIMIT);
        ArrayNode arr = out.putArray("properties");
        ArrayNode truncatedValues = null;
        boolean truncatedProps = false;
        for (Prop prop : sorted) {
            if (arr.size() >= PROPERTY_LIMIT) {
                truncatedProps = true;
                break;
            }
            ObjectNode entry = arr.addObject();
            entry.put("name", prop.name());
            ArrayNode values = entry.putArray("values");
            for (String value : prop.values()) {
                if (values.size() >= VALUE_LIMIT) {
                    if (truncatedValues == null) truncatedValues = out.putArray("truncated_values");
                    truncatedValues.add(prop.name());
                    break;
                }
                values.add(value);
            }
        }
        if (truncatedProps) out.put("truncated_properties", true);
        return out;
    }
}
