package mcai.paper;

import java.util.Map;
import java.util.Properties;

/**
 * Config precedence: env > file. The adapter token is env-only and is never
 * read from the properties file (secret hygiene rule).
 */
public final class PluginConfig {
    public record Values(String connectorUrl, String adapterToken, String adapterId,
                         int opsPerTick, long msPerTick, int fineEditMaxCalls, int lockTtlMinutes,
                         boolean embeddedEnabled, String embeddedHost, int embeddedPort) {}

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
        return new Values(connectorUrl, adapterToken, adapterId, opsPerTick, msPerTick, fineEdit, lockTtl,
            embedded, embeddedHost, embeddedPort);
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
