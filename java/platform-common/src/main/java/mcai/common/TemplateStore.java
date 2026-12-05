package mcai.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import mcai.core.TemplateCodec;

/** Portable op-JSON templates: builtin prefabs (classpath) + local saves under the config dir. */
public final class TemplateStore {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    /** Prefabs shipped inside the adapter/core jar (resources/templates/<name>.json). */
    public static final List<String> BUILTINS = List.of("hut-8x8", "tower-r6", "walkway-4x16");
    private final Path dir;

    public TemplateStore(Path dir) {
        this.dir = dir;
    }

    public void save(String name, ObjectNode bounds, ArrayNode ops) {
        TemplateCodec.save(fileFor(name), new TemplateCodec.TemplateDef(name, bounds, toList(ops)));
    }

    public TemplateCodec.TemplateDef load(String name) {
        Path file = fileFor(name);
        if (Files.exists(file)) return TemplateCodec.load(file);
        if (BUILTINS.contains(name)) return loadBuiltin(name);
        throw new IllegalStateException("unknown template " + name);
    }

    public boolean exists(String name) {
        try {
            return Files.exists(fileFor(name)) || BUILTINS.contains(name);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public List<String> list() {
        List<String> names = new ArrayList<>();
        Set<String> seen = new HashSet<>(BUILTINS);
        names.addAll(BUILTINS);
        if (Files.isDirectory(dir)) {
            try (Stream<Path> files = Files.list(dir)) {
                files.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .map(p -> p.getFileName().toString().replace(".json", ""))
                    .filter(seen::add)
                    .forEach(names::add);
            } catch (IOException e) {
                throw new IllegalStateException("failed to list templates in " + dir, e);
            }
        }
        return names;
    }

    private static TemplateCodec.TemplateDef loadBuiltin(String name) {
        try (InputStream in = TemplateStore.class.getResourceAsStream("/templates/" + name + ".json")) {
            if (in == null) throw new IllegalStateException("builtin template missing: " + name);
            JsonNode root = MAPPER.readTree(in);
            List<JsonNode> ops = new ArrayList<>();
            root.get("ops").forEach(ops::add);
            return new TemplateCodec.TemplateDef(root.path("name").asText(name), root.get("bounds"), ops);
        } catch (IOException e) {
            throw new IllegalStateException("failed to read builtin template " + name, e);
        }
    }

    private Path fileFor(String name) {
        if (!name.matches("[a-z0-9_-]+")) throw new IllegalArgumentException("invalid template name: " + name);
        return dir.resolve(name + ".json");
    }

    private static List<com.fasterxml.jackson.databind.JsonNode> toList(ArrayNode ops) {
        List<com.fasterxml.jackson.databind.JsonNode> list = new ArrayList<>();
        ops.forEach(list::add);
        return list;
    }
}
