package mcai.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Properties;
import java.util.Set;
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

    @Test
    void aiDefaultsOffAndGateRequiresModeBaseKeyModel() {
        PluginConfig.Values off = PluginConfig.load(Map.of("MC_AI_EMBEDDED", "true"), file());
        assertFalse(PluginConfig.directAiEnabled(off));
        PluginConfig.Values ready = PluginConfig.load(Map.of(
            "MC_AI_EMBEDDED", "true", "MC_AI_AI_MODE", "direct",
            "MC_AI_AI_BASE_URL", "http://llm.local/v1",
            "MC_AI_AI_API_KEY", "sk-env", "MC_AI_AI_MODEL", "m1"), file());
        assertTrue(PluginConfig.directAiEnabled(ready));
    }

    @Test
    void aiApiKeyFromFileIsAllowedButEnvWins() {
        Properties p = file();
        p.setProperty("ai-mode", "direct");
        p.setProperty("ai-base-url", "http://file-llm/v1");
        p.setProperty("ai-api-key", "sk-file");
        p.setProperty("ai-model", "m-file");
        PluginConfig.Values v = PluginConfig.load(Map.of(), p);
        assertTrue(PluginConfig.directAiEnabled(v)); // ADR-011 opt-in exception
        PluginConfig.Values envWins = PluginConfig.load(Map.of("MC_AI_AI_BASE_URL", "http://env-llm/v1"), p);
        assertEquals("http://env-llm/v1", envWins.aiBaseUrl());
    }

    @Test
    void deniedBlocksDefaultToTheThreeGriefProneIds() {
        PluginConfig.Values v = PluginConfig.load(Map.of(), file());
        assertEquals(Set.of("minecraft:bedrock", "minecraft:barrier", "minecraft:command_block"),
            v.deniedBlocks());
    }

    @Test
    void deniedBlocksFromFileAndEnvOverride() {
        Properties p = file();
        p.setProperty("denied-blocks", "minecraft:bedrock,minecraft:tnt");
        assertEquals(Set.of("minecraft:bedrock", "minecraft:tnt"),
            PluginConfig.load(Map.of(), p).deniedBlocks());
        assertEquals(Set.of("minecraft:sponge"),
            PluginConfig.load(Map.of("MC_AI_DENIED_BLOCKS", "minecraft:sponge"), p).deniedBlocks(),
            "env must win over the file");
    }

    @Test
    void emptyDeniedBlocksDisablesTheList() {
        Properties p = file();
        p.setProperty("denied-blocks", "");
        assertTrue(PluginConfig.load(Map.of(), p).deniedBlocks().isEmpty());
        assertTrue(PluginConfig.load(Map.of("MC_AI_DENIED_BLOCKS", " "), file()).deniedBlocks().isEmpty());
    }

    @Test
    void accessModeDefaultsToAskEveryTimeSinceV0150() {
        PluginConfig.Values v = PluginConfig.load(Map.of(), file());
        assertEquals(mcai.core.AccessMode.ASK_EVERY_TIME, v.accessMode());
        assertEquals("default", v.accessModeSource());
    }

    @Test
    void accessModeFromFileIsCaseInsensitive() {
        Properties p = file();
        p.setProperty("access-mode", "AskEveryTime");
        PluginConfig.Values v = PluginConfig.load(Map.of(), p);
        assertEquals(mcai.core.AccessMode.ASK_EVERY_TIME, v.accessMode());
        assertEquals("file", v.accessModeSource());
    }

    @Test
    void accessModeEnvWinsOverFile() {
        Properties p = file();
        p.setProperty("access-mode", "askeverytime");
        PluginConfig.Values v = PluginConfig.load(Map.of("MC_AI_ACCESS", "AUTOAPPROVE"), p);
        assertEquals(mcai.core.AccessMode.AUTO_APPROVE, v.accessMode());
        assertEquals("env", v.accessModeSource());
    }

    @Test
    void unknownAccessModeFallsBackToDevelopmentDefault() {
        Properties p = file();
        p.setProperty("access-mode", "chaos");
        PluginConfig.Values fromFile = PluginConfig.load(Map.of(), p);
        assertEquals(mcai.core.AccessMode.ASK_EVERY_TIME, fromFile.accessMode());
        assertEquals("default", fromFile.accessModeSource());
        PluginConfig.Values fromEnv = PluginConfig.load(Map.of("MC_AI_ACCESS", "chaos"), file());
        assertEquals(mcai.core.AccessMode.ASK_EVERY_TIME, fromEnv.accessMode());
        assertEquals("default", fromEnv.accessModeSource());
    }
}
