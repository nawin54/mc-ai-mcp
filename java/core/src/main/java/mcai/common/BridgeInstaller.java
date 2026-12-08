package mcai.common;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Writes the stdio bridge bundled in the adapter jar (resource
 * /bridge/mcp-bridge.mjs, merged from :java:core) to a stable local path.
 */
public final class BridgeInstaller {
    private static final String RESOURCE = "/bridge/mcp-bridge.mjs";
    private static final String FILE_NAME = "mcp-bridge.mjs";

    private BridgeInstaller() {}

    /** Installs the bridge under {@code dir} and returns the absolute file path. */
    public static String install(Path dir) {
        try (InputStream in = BridgeInstaller.class.getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException("bridge resource missing");
            byte[] bytes = in.readAllBytes();
            Files.createDirectories(dir);
            Path target = dir.resolve(FILE_NAME);
            boolean unchanged = Files.isRegularFile(target)
                && Arrays.equals(Files.readAllBytes(target), bytes);
            if (!unchanged) Files.write(target, bytes);
            return target.toAbsolutePath().toString();
        } catch (IOException e) {
            throw new IllegalStateException("cannot install bridge: " + e.getMessage(), e);
        }
    }
}
