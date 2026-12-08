package mcai.common;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BridgeInstallerTest {
    @TempDir
    Path tmp;

    @Test
    void installsAbsolutePathWithResourceBytesAndIsIdempotent() throws Exception {
        Path dir = tmp.resolve("bridge");
        String path = BridgeInstaller.install(dir);
        Path file = Path.of(path);
        assertTrue(file.isAbsolute());
        assertEquals(dir.resolve("mcp-bridge.mjs").toAbsolutePath(), file);
        assertTrue(Files.isRegularFile(file));
        byte[] expected;
        try (InputStream in = getClass().getResourceAsStream("/bridge/mcp-bridge.mjs")) {
            assertNotNull(in, "bridge resource missing from test classpath");
            expected = in.readAllBytes();
        }
        assertArrayEquals(expected, Files.readAllBytes(file));

        String again = BridgeInstaller.install(dir);
        assertEquals(path, again);
        assertArrayEquals(expected, Files.readAllBytes(file));
    }
}
