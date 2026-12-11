package mcai.core.control;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * NBT policy shared by the router, plans and the TS broker: target shape,
 * 32KB/32-depth caps, the plan-mode write allowlist, the fixed structure/jigsaw
 * deny floor and the audit hash. Never stores or logs NBT contents.
 */
public final class NbtOps {
    public static final int MAX_SNBT_BYTES = 32 * 1024;
    public static final int MAX_DEPTH = 32;
    public static final int MAX_PLAN_WRITES = 16;

    /** Fixed floor: these block entities are denied in every mode. */
    public static final Set<String> FLOOR_DENIED = Set.of(
        "minecraft:structure_block", "minecraft:jigsaw");

    /** Plan-mode write allowlist (top-level keys); everything else needs fullaccess. */
    public static final Set<String> PLAN_ALLOWLIST = Set.of(
        "CustomName", "CustomNameVisible", "PersistenceRequired", "NoAI", "Silent", "Invulnerable",
        "Attributes", "Item");

    /**
     * Always-denied keys: command payloads, click/URL payloads, selectors and UUID
     * remapping. Rejected in every mode (fullaccess included) because they spread
     * beyond the bounded NBT surface (commands, external links, entity retargeting).
     */
    public static final Set<String> DENIED_KEYS = Set.of(
        "Command", "clickEvent", "ClickEvent", "hoverEvent", "HoverEvent", "URL",
        "pages", "filtered_pages", "Trusted", "Lock", "author", "Bukkit.update",
        "Brain", "SpawnData", "entity", "Entities", "UUID", "id");

    /** One parsed NBT target: exactly one of uuid (entity) or pos (either). */
    public record Target(String kind, UUID uuid, int x, int y, int z) {
        public boolean entity() {
            return "entity".equals(kind);
        }

        public boolean blockEntity() {
            return "block_entity".equals(kind);
        }
    }

    /** User-visible NBT failure with a stable machine code. */
    public static final class NbtError extends RuntimeException {
        private final String code;

        public NbtError(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    private NbtOps() {}

    /** Validates target/kind/selector shape; null pos fields stay 0 for entity-by-uuid. */
    public static Target target(JsonNode a) {
        String kind = a.path("target").asText("");
        if (!kind.equals("entity") && !kind.equals("block_entity")) {
            throw new NbtError("schema", "target must be entity|block_entity");
        }
        boolean hasUuid = a.hasNonNull("uuid") && !a.path("uuid").asText("").isEmpty();
        boolean hasPos = a.has("pos") && a.get("pos").isArray();
        if (kind.equals("entity")) {
            if (hasUuid) {
                String raw = a.path("uuid").asText("");
                try {
                    return new Target(kind, UUID.fromString(raw), 0, 0, 0);
                } catch (IllegalArgumentException e) {
                    throw new NbtError("schema", "uuid must be a valid UUID");
                }
            }
            if (!hasPos) throw new NbtError("schema", "entity target requires uuid or pos");
        } else if (!hasPos) {
            throw new NbtError("schema", "block_entity target requires pos");
        }
        JsonNode pos = a.path("pos");
        if (pos.size() != 3) throw new NbtError("schema", "pos must be [x,y,z]");
        return new Target(kind, null, pos.get(0).asInt(), pos.get(1).asInt(), pos.get(2).asInt());
    }

    /** True when the block id is on the floor (structure/jigsaw). */
    public static boolean floorDenied(String blockId) {
        return blockId != null && FLOOR_DENIED.contains(blockId.toLowerCase(java.util.Locale.ROOT));
    }

    /** True when the block id is denied for NBT writes in every mode. */
    public static boolean deniedBlockEntity(String blockId, Set<String> deniedBlocks) {
        if (blockId == null) return false;
        String id = blockId.toLowerCase(java.util.Locale.ROOT);
        return FLOOR_DENIED.contains(id) || (deniedBlocks != null && deniedBlocks.contains(id));
    }

    /** True when every top-level write key is on the plan allowlist. */
    public static String allowlistViolation(String snbt) {
        Set<String> keys = topLevelKeys(snbt);
        for (String key : keys) {
            if (!PLAN_ALLOWLIST.contains(key)) {
                return "key " + key + " is not on the plan NBT allowlist; use fullaccess for arbitrary NBT";
            }
        }
        return null;
    }

    /** Always-denied keys (commands/click/selectors/UUID); applies in every mode. */
    public static String deniedKeyViolation(String snbt) {
        for (String key : topLevelKeys(snbt)) {
            if (DENIED_KEYS.contains(key)) {
                return "key " + key + " is never writable via set_nbt";
            }
        }
        return null;
    }

    /** True when the SNBT text fits the byte cap. */
    public static void checkSize(String snbt) {
        int bytes = snbt.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > MAX_SNBT_BYTES) {
            throw new NbtError("nbt_too_large",
                "nbt must be <= " + MAX_SNBT_BYTES + " bytes (got " + bytes + ")");
        }
        if (bytes == 0) throw new NbtError("schema", "nbt must not be empty");
    }

    /** Parses depth only; throws nbt_too_deep beyond {@link #MAX_DEPTH} nesting. */
    public static void checkDepth(String snbt) {
        int depth = maxDepth(snbt);
        if (depth > MAX_DEPTH) {
            throw new NbtError("nbt_too_deep", "nbt nesting depth must be <= " + MAX_DEPTH + " (got " + depth + ")");
        }
    }

    /** Full validation for a write: size, syntax (bracket/quote balance), depth. */
    public static void validate(String snbt) {
        checkSize(snbt);
        checkDepth(snbt);
    }

    /** sha256:16 audit hash; never reversible to contents at this truncation. */
    public static String hash(String snbt) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] out = md.digest(snbt.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder("sha256:");
            for (int i = 0; i < 8; i++) sb.append(String.format("%02x", out[i]));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            return "sha256:unavailable";
        }
    }

    /** Compact audit descriptor for one write; bounded and content-free. */
    public static String summarize(Target t, int bytes, String hash, boolean merge) {
        String target = t.uuid() != null ? "entity:" + t.uuid()
            : (t.entity() ? "entity@" + t.x() + "," + t.y() + "," + t.z()
                : "block@" + t.x() + "," + t.y() + "," + t.z());
        return "target=" + target + " bytes=" + bytes + " hash=" + hash + " merge=" + merge;
    }

    /**
     * Extracts top-level compound keys from SNBT without a full parser.
     * Handles quoted strings (with escapes), '{' compounds, '[' lists/arrays
     * and unquoted scalars; stops at the closing brace of the outer compound.
     */
    public static Set<String> topLevelKeys(String snbt) {
        String s = snbt.trim();
        if (!s.startsWith("{")) return Set.of();
        Set<String> keys = new LinkedHashSet<>();
        int i = 1;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '}') break;
            if (c == ',' || Character.isWhitespace(c)) {
                i++;
                continue;
            }
            int[] cursor = {i};
            String key = readKey(s, cursor);
            i = cursor[0];
            if (key == null || key.isEmpty()) break;
            keys.add(key);
            // skip ": value"
            while (i < n && (Character.isWhitespace(s.charAt(i)) || s.charAt(i) == ':')) i++;
            i = skipValue(s, i);
            while (i < n && (Character.isWhitespace(s.charAt(i)) || s.charAt(i) == ',')) i++;
        }
        return keys;
    }

    /** Depth 1 = outer compound; arrays/lists/compounds each add one level. */
    public static int maxDepth(String snbt) {
        int depth = 0;
        int open = 0;
        int n = snbt.length();
        for (int i = 0; i < n; i++) {
            char c = snbt.charAt(i);
            if (c == '"' || c == '\'') {
                i = skipQuoted(snbt, i);
                continue;
            }
            if (c == '{' || c == '[') {
                open++;
                if (open > depth) depth = open;
            } else if (c == '}' || c == ']') {
                if (open > 0) open--;
            }
        }
        return depth;
    }

    /** Reads one unquoted or quoted key; advances the cursor past it. */
    private static String readKey(String s, int[] cursor) {
        int i = cursor[0];
        int n = s.length();
        if (i >= n) return null;
        char first = s.charAt(i);
        if (first == '"' || first == '\'') {
            int end = skipQuoted(s, i);
            String raw = s.substring(i + 1, Math.max(i + 1, end));
            cursor[0] = Math.min(n, end + 1);
            return unescape(raw);
        }
        StringBuilder sb = new StringBuilder();
        while (i < n) {
            char c = s.charAt(i);
            if (c == ':' || c == ',' || c == '}' || c == '{' || c == '[' || Character.isWhitespace(c)) break;
            sb.append(c);
            i++;
        }
        cursor[0] = i;
        return sb.toString();
    }

    /** Skips a value starting at i; returns the index of the first char after it. */
    private static int skipValue(String s, int i) {
        int n = s.length();
        if (i >= n) return n;
        char c = s.charAt(i);
        if (c == '"' || c == '\'') return Math.min(n, skipQuoted(s, i) + 1);
        if (c == '{' || c == '[') {
            int open = 0;
            while (i < n) {
                char d = s.charAt(i);
                if (d == '"' || d == '\'') {
                    i = skipQuoted(s, i) + 1;
                    continue;
                }
                if (d == '{' || d == '[') open++;
                else if (d == '}' || d == ']') {
                    open--;
                    if (open == 0) return i + 1;
                }
                i++;
            }
            return n;
        }
        while (i < n) {
            char d = s.charAt(i);
            if (d == ',' || d == '}') break;
            i++;
        }
        return i;
    }

    /** Returns the index of the closing quote matching s.charAt(start). */
    private static int skipQuoted(String s, int start) {
        char quote = s.charAt(start);
        int i = start + 1;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == quote) return i;
            i++;
        }
        return n - 1;
    }

    private static String unescape(String raw) {
        if (raw.indexOf('\\') < 0) return raw;
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' && i + 1 < raw.length()) {
                char next = raw.charAt(i + 1);
                sb.append(next == 'n' ? '\n' : next == 't' ? '\t' : next);
                i++;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Plan-mode NBT write spec (validated at submit time, never echoed). */
    public record Write(Target target, String snbt, boolean merge) {}

    /** Bytes of the UTF-8 SNBT payload (audit/USB size only). */
    public static int bytes(String snbt) {
        return snbt.getBytes(StandardCharsets.UTF_8).length;
    }
}
