package mcai.paper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class PluginConfigTest {
    private Properties file() {
        Properties p = new Properties();
        p.setProperty("connector-url", "ws://file:8765/adapter");
        p.setProperty("adapter-id", "file-adapter");
        p.setProperty("ops-per-tick", "1024");
        p.setProperty("ms-per-tick", "6");
        p.setProperty("fine-edit-max-calls", "128");
        p.setProperty("lock-ttl-minutes", "45");
        return p;
    }

    @Test
    void envOverridesFile() {
        PluginConfig.Values v = PluginConfig.load(
            Map.of("MC_AI_CONNECTOR_URL", "ws://env:1/x", "MC_AI_ADAPTER_TOKEN", "tok",
                "MC_AI_OPS_PER_TICK", "4096"),
            file());
        assertEquals("ws://env:1/x", v.connectorUrl());
        assertEquals(4096, v.opsPerTick());
        assertEquals("file-adapter", v.adapterId());
        assertEquals(6L, v.msPerTick());
    }

    @Test
    void tokenIsEnvOnly() {
        Properties p = file();
        p.setProperty("adapter-token", "file-token-must-be-ignored");
        PluginConfig.Values v = PluginConfig.load(Map.of(), p);
        assertNull(v.adapterToken());
        assertFalse(PluginConfig.usable(v));
    }

    @Test
    void usableOnlyWithUrlAndToken() {
        PluginConfig.Values ok = PluginConfig.load(
            Map.of("MC_AI_CONNECTOR_URL", "ws://x/y", "MC_AI_ADAPTER_TOKEN", "tok"), file());
        assertTrue(PluginConfig.usable(ok));
    }
}
