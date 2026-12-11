package mcai.common;

import java.util.Map;
import java.util.Properties;
import java.util.Set;
import mcai.core.AccessMode;
import mcai.core.DeniedBlocks;

/**
 * Config precedence: env > file. The adapter token is env-only and is never
 * read from the properties file (secret hygiene rule).
 */
public final class PluginConfig {
    public record Values(String connectorUrl, String adapterToken, String adapterId,
                         int opsPerTick, long msPerTick, int fineEditMaxCalls, int lockTtlMinutes,
                         boolean embeddedEnabled, String embeddedHost, int embeddedPort,
                         String aiMode, String aiBaseUrl, String aiApiKey, String aiModel,
                         String aiEffort, String aiVision, boolean aiApproval, boolean enableActions,
                         Set<String> deniedBlocks, AccessMode accessMode, String accessModeSource) {}

    private PluginConfig() {}

    public static Values load(Map<String, String> env, Properties file) {
        String connectorUrl = env.getOrDefault("MC_AI_CONNECTOR_URL",
            file.getProperty("connector-url", "")).trim();
        String adapterToken = env.get("MC_AI_ADAPTER_TOKEN"); // env-only by policy
        String adapterId = env.getOrDefault("MC_AI_ADAPTER_ID", file.getProperty("adapter-id", "paper-1"));
        int opsPerTick = intOf(env, "MC_AI_OPS_PER_TICK", file, "ops-per-tick", 8192);
        long msPerTick = longOf(env, "MC_AI_MS_PER_TICK", file, "ms-per-tick", 8);
        int fineEdit = intOf(env, "MC_AI_FINE_EDIT_MAX_CALLS", file, "fine-edit-max-calls", 512);
        int lockTtl = intOf(env, "MC_AI_LOCK_TTL_MINUTES", file, "lock-ttl-minutes", 30);
        boolean embedded = boolOf(env, "MC_AI_EMBEDDED", file, "embedded-mcp", false);
        String embeddedHost = env.getOrDefault("MC_AI_EMBEDDED_HOST", file.getProperty("embedded-host", "127.0.0.1"));
        int embeddedPort = intOf(env, "MC_AI_EMBEDDED_PORT", file, "embedded-port", 8877);
        String aiMode = env.getOrDefault("MC_AI_AI_MODE", file.getProperty("ai-mode", "off"));
        String aiBaseUrl = env.getOrDefault("MC_AI_AI_BASE_URL", file.getProperty("ai-base-url", ""));
        // api_key may live in the plugin config file by ADR-011 (opt-in direct mode);
        // env still wins when present.
        String aiApiKey = env.getOrDefault("MC_AI_AI_API_KEY", file.getProperty("ai-api-key", ""));
        String aiModel = env.getOrDefault("MC_AI_AI_MODEL", file.getProperty("ai-model", ""));
        String aiEffort = env.getOrDefault("MC_AI_AI_EFFORT", file.getProperty("ai-effort", "med"));
        String aiVision = env.getOrDefault("MC_AI_AI_VISION", file.getProperty("ai-vision", "ir"));
        boolean aiApproval = boolOf(env, "MC_AI_AI_APPROVAL", file, "ai-approval", true);
        // Live actions (teleport/give/message/time/weather/sound); default ON since v0.15.0.
        boolean enableActions = boolOf(env, "MC_AI_ENABLE_ACTIONS", file, "enable-actions", true);
        // Blocks that build ops must never place (default bedrock/barrier/command_block).
        String deniedRaw = env.get(DeniedBlocks.ENV_KEY);
        if (deniedRaw == null) deniedRaw = file.getProperty(DeniedBlocks.CONFIG_KEY);
        Set<String> deniedBlocks = DeniedBlocks.parse(deniedRaw);
        // Access mode: env wins; unknown values fall back to the development default.
        String accessRaw = env.get(AccessMode.ENV_KEY);
        String accessSource = "env";
        if (accessRaw == null) {
            accessRaw = file.getProperty(AccessMode.CONFIG_KEY);
            accessSource = "file";
        }
        AccessMode accessMode = AccessMode.parse(accessRaw);
        if (accessMode == null) {
            accessMode = AccessMode.DEVELOPMENT_DEFAULT;
            accessSource = "default";
        }
        return new Values(connectorUrl, adapterToken, adapterId, opsPerTick, msPerTick, fineEdit, lockTtl,
            embedded, embeddedHost, embeddedPort, aiMode, aiBaseUrl, aiApiKey, aiModel, aiEffort, aiVision,
            aiApproval, enableActions, deniedBlocks, accessMode, accessSource);
    }

    public static boolean usable(Values values) {
        boolean broker = values.connectorUrl() != null && !values.connectorUrl().isBlank()
            && values.adapterToken() != null && !values.adapterToken().isBlank();
        return values.embeddedEnabled() || broker;
    }

    public static boolean brokerConfigured(Values values) {
        return values.connectorUrl() != null && !values.connectorUrl().isBlank()
            && values.adapterToken() != null && !values.adapterToken().isBlank();
    }

    public static boolean directAiEnabled(Values values) {
        return "direct".equalsIgnoreCase(values.aiMode())
            && !values.aiBaseUrl().isBlank() && !values.aiApiKey().isBlank() && !values.aiModel().isBlank();
    }

    private static boolean boolOf(Map<String, String> env, String envKey, Properties file, String fileKey, boolean fallback) {
        String raw = env.get(envKey);
        if (raw == null) raw = file.getProperty(fileKey);
        return raw == null ? fallback : Boolean.parseBoolean(raw.trim());
    }

    private static int intOf(Map<String, String> env, String envKey, Properties file, String fileKey, int fallback) {
        String raw = env.get(envKey);
        if (raw == null) raw = file.getProperty(fileKey);
        return raw == null ? fallback : Integer.parseInt(raw.trim());
    }

    private static long longOf(Map<String, String> env, String envKey, Properties file, String fileKey, long fallback) {
        String raw = env.get(envKey);
        if (raw == null) raw = file.getProperty(fileKey);
        return raw == null ? fallback : Long.parseLong(raw.trim());
    }
}
