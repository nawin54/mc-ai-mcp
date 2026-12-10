package mcai.core;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * User-configurable deny-list of blocks that build ops must never place.
 * Defaults to the three grief-prone ids; an explicitly empty list disables it.
 */
public final class DeniedBlocks {
    public static final String CONFIG_KEY = "denied-blocks";
    public static final String ENV_KEY = "MC_AI_DENIED_BLOCKS";
    public static final String DEFAULT_CSV = "minecraft:bedrock,minecraft:barrier,minecraft:command_block";
    public static final Set<String> DEFAULT =
        Set.copyOf(List.of("minecraft:bedrock", "minecraft:barrier", "minecraft:command_block"));

    private DeniedBlocks() {}

    /** null -> default list; blank -> empty set (explicit opt-out). */
    public static Set<String> parse(String csv) {
        if (csv == null) return DEFAULT;
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String part : csv.split(",")) {
            String id = part.trim().toLowerCase(Locale.ROOT);
            if (!id.isEmpty()) out.add(id);
        }
        return Set.copyOf(out);
    }

    public static boolean blocked(Set<String> denied, String blockId) {
        return denied != null && blockId != null && denied.contains(blockId.toLowerCase(Locale.ROOT));
    }

    public static boolean validId(String id) {
        return id != null && id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+");
    }

    public static String csv(Set<String> ids) {
        return String.join(",", new TreeSet<>(ids));
    }

    public static String display(Set<String> ids) {
        return ids.isEmpty() ? "(empty - deny-list disabled)" : csv(ids);
    }

    public record CommandResult(Set<String> blocks, boolean changed, String message) {}

    /** Shared /aibuild config deny <list|add|remove> logic; throws IllegalArgumentException on bad input. */
    public static CommandResult command(Set<String> current, String action, String id) {
        Set<String> now = current == null ? DEFAULT : current;
        String act = action == null ? "list" : action.trim().toLowerCase(Locale.ROOT);
        switch (act) {
            case "list":
                return new CommandResult(now, false, "denied-blocks = " + display(now));
            case "add": {
                String value = requireId(id);
                LinkedHashSet<String> next = new LinkedHashSet<>(now);
                boolean added = next.add(value);
                return new CommandResult(Set.copyOf(next), added,
                    (added ? "added " + value : value + " is already listed")
                        + "; denied-blocks = " + display(next));
            }
            case "remove": {
                String value = requireId(id);
                LinkedHashSet<String> next = new LinkedHashSet<>(now);
                boolean removed = next.remove(value);
                return new CommandResult(Set.copyOf(next), removed,
                    (removed ? "removed " + value : value + " is not on the denied-blocks list")
                        + "; denied-blocks = " + display(next));
            }
            default:
                return new CommandResult(now, false, "usage: /aibuild config deny <list|add <id>|remove <id>>");
        }
    }

    private static String requireId(String id) {
        if (!validId(id)) {
            throw new IllegalArgumentException("invalid block id " + id + " (expected namespace:path, lowercase)");
        }
        return id;
    }
}
