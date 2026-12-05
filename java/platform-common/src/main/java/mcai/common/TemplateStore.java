package mcai.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import mcai.core.TemplateCodec;

/** Portable op-JSON templates under plugins/mc-ai-mcp/templates (native export = Phase 2 boundary). */
public final class TemplateStore {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final Path dir;

    public TemplateStore(Path dir) {
        this.dir = dir;
    }

    public void save(String name, ObjectNode bounds, ArrayNode ops) {
        TemplateCodec.save(fileFor(name), new TemplateCodec.TemplateDef(name, bounds, toList(ops)));
    }

    public TemplateCodec.TemplateDef load(String name) {
        return TemplateCodec.load(fileFor(name));
    }

    public boolean exists(String name) {
        return Files.exists(fileFor(name));
    }

    public List<String> list() {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> files = Files.list(dir)) {
            List<String> names = new ArrayList<>();
            files.filter(p -> p.getFileName().toString().endsWith(".json"))
                .forEach(p -> names.add(p.getFileName().toString().replace(".json", "")));
            return names;
        } catch (IOException e) {
            throw new IllegalStateException("failed to list templates in " + dir, e);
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
