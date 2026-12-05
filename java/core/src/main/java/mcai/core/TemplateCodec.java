package mcai.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/** Portable template format (op-JSON) shared by Java adapters; native exports are adapter-specific. */
public final class TemplateCodec {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public record TemplateDef(String name, JsonNode bounds, List<JsonNode> ops) {}

    public static void save(Path file, TemplateDef def) {
        try {
            ObjectNode root = MAPPER.createObjectNode();
            root.put("name", def.name());
            root.set("bounds", def.bounds());
            ArrayNode ops = root.putArray("ops");
            for (JsonNode op : def.ops()) ops.add(op);
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            MAPPER.writeValue(tmp.toFile(), root);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new IllegalStateException("failed to write template " + file, e);
        }
    }

    public static TemplateDef load(Path file) {
        try {
            JsonNode root = MAPPER.readTree(file.toFile());
            List<JsonNode> ops = new ArrayList<>();
            for (JsonNode op : root.get("ops")) ops.add(op);
            return new TemplateDef(root.get("name").asText(), root.get("bounds"), ops);
        } catch (IOException e) {
            throw new IllegalStateException("failed to read template " + file, e);
        }
    }
}
