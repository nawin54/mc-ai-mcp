package mcai.core;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;

/** Per-session last-applied op seq, persisted atomically as JSON so restarts resume correctly. */
public final class WatermarkStore {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final Path file;
    private final Map<String, Long> watermarks;

    public WatermarkStore(Path file) {
        this.file = file;
        this.watermarks = load(file);
    }

    public synchronized long lastApplied(String sessionId) {
        return watermarks.getOrDefault(sessionId, 0L);
    }

    public synchronized Map<String, Long> snapshot() {
        return new HashMap<>(watermarks);
    }

    public synchronized void mark(String sessionId, long seq) {
        if (seq <= lastApplied(sessionId)) return;
        watermarks.put(sessionId, seq);
        save();
    }

    private Map<String, Long> load(Path path) {
        try {
            if (!Files.exists(path)) return new HashMap<>();
            return MAPPER.readValue(path.toFile(), new TypeReference<Map<String, Long>>() {});
        } catch (IOException e) {
            throw new IllegalStateException("failed to read watermark file " + path, e);
        }
    }

    private void save() {
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            MAPPER.writeValue(tmp.toFile(), watermarks);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new IllegalStateException("failed to write watermark file " + file, e);
        }
    }
}
