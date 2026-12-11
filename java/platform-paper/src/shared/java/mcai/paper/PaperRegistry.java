package mcai.paper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/**
 * search_registry catalogs for Paper. Items come from the Material enum
 * (stable across the shared 1.16.5-1.21.x source set); dimension keys come
 * from the live NMS dimension registry via reflection, falling back to the
 * three vanilla keys when the server is absent or uses legacy relocations.
 * The enum rows are reduced through {@link #catalog} so the filter/format
 * rules stay unit-testable without a live server (Material needs one to init).
 */
final class PaperRegistry {
    static final List<String> VANILLA_DIMENSIONS = List.of(
        "minecraft:overworld", "minecraft:the_nether", "minecraft:the_end");

    /** One Material enum row: upper-case name plus block/item membership. */
    record Row(String name, boolean block, boolean item) {}

    private PaperRegistry() {}

    static List<String> ids(String kind) {
        return switch (kind == null ? "" : kind) {
            case "entity" -> entityIds();
            case "item" -> materialRows(true);
            case "dimension" -> dimensionIds();
            default -> materialRows(false);
        };
    }

    /** Filters LEGACY_ rows and formats namespaced ids (substring match happens upstream). */
    static List<String> catalog(Iterable<Row> rows, boolean items) {
        List<String> out = new ArrayList<>();
        for (Row row : rows) {
            String name = row.name();
            if (name.startsWith("LEGACY_") || (items ? !row.item() : !row.block())) continue;
            out.add("minecraft:" + name.toLowerCase(Locale.ROOT));
        }
        return out;
    }

    private static List<String> materialRows(boolean items) {
        List<Row> rows = new ArrayList<>();
        for (org.bukkit.Material m : org.bukkit.Material.values()) {
            rows.add(new Row(m.name(), m.isBlock(), m.isItem()));
        }
        return catalog(rows, items);
    }

    private static List<String> entityIds() {
        List<String> out = new ArrayList<>();
        for (org.bukkit.entity.EntityType t : org.bukkit.entity.EntityType.values()) {
            String name = t.name().toLowerCase(Locale.ROOT);
            if (!name.equals("unknown")) out.add("minecraft:" + name);
        }
        return out;
    }

    /** Vanilla keys plus datapack dimensions when the server exposes them. */
    private static List<String> dimensionIds() {
        TreeSet<String> out = new TreeSet<>(VANILLA_DIMENSIONS);
        try {
            org.bukkit.Server server = org.bukkit.Bukkit.getServer();
            if (server == null) return new ArrayList<>(out);
            Object nmsServer = server.getClass().getMethod("getServer").invoke(server);
            Object registryAccess = nmsServer.getClass().getMethod("registryAccess").invoke(nmsServer);
            Object dimensionKey = Class.forName("net.minecraft.core.registries.Registries")
                .getField("DIMENSION").get(null);
            Object registry = Class.forName("net.minecraft.core.RegistryAccess")
                .getMethod("registryOrThrow", Class.forName("net.minecraft.resources.ResourceKey"))
                .invoke(registryAccess, dimensionKey);
            Object keys = Class.forName("net.minecraft.core.Registry").getMethod("keySet").invoke(registry);
            for (Object key : (Iterable<?>) keys) out.add(String.valueOf(key));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // legacy or relocated server build: keep the vanilla fallback
        }
        return new ArrayList<>(out);
    }
}
