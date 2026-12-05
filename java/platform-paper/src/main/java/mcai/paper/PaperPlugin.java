package mcai.paper;

import com.fasterxml.jackson.databind.JsonNode;
import mcai.connector.ConnectorClient;
import mcai.core.WatermarkStore;
import org.bukkit.plugin.java.JavaPlugin;

/** Thin data-plane plugin: dials the MCP server, applies dispatched ops, acks results. */
public final class PaperPlugin extends JavaPlugin {
    private ConnectorClient client;
    private PaperWorldWriter writer;
    private OpExecutor executor;
    private PluginConfig.Values config;

    @Override
    public void onEnable() {
        config = loadAdapterConfig();
        if (!PluginConfig.usable(config)) {
            getLogger().severe("MC_AI_CONNECTOR_URL / MC_AI_ADAPTER_TOKEN missing - disabling mc-ai-mcp");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        if (getServer().getWorlds().isEmpty()) {
            getLogger().severe("no worlds loaded - disabling mc-ai-mcp");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        var command = getCommand("aibuild");
        if (command != null) command.setExecutor(new Commands(this));
        writer = new PaperWorldWriter(getServer().getWorlds().get(0));
        executor = new OpExecutor(writer, new SnapshotRing(8),
            new TemplateStore(getDataFolder().toPath().resolve("templates")));
        WatermarkStore watermarks = new WatermarkStore(getDataFolder().toPath().resolve("watermarks.json"));
        client = new ConnectorClient(
            java.net.URI.create(config.connectorUrl()), config.adapterId(), config.adapterToken(),
            (sessionId, ops) -> getServer().getScheduler().runTask(this,
                () -> ops.forEach(op -> executeOp(sessionId, op))),
            watermarks::snapshot,
            org.bukkit.Bukkit::getAverageTickTime,
            () -> Math.min(20.0, org.bukkit.Bukkit.getTPS()[0]),
            5000, 500, 30000);
        client.setHeightmapResponder((minX, minZ, dx, dz, maxY) -> writer.heightmap(minX, minZ, dx, dz, maxY));
        client.start();
        getLogger().info("mc-ai-mcp adapter connected as " + config.adapterId());
    }

    private PluginConfig.Values loadAdapterConfig() {
        java.util.Properties props = new java.util.Properties();
        try {
            java.nio.file.Path file = getDataFolder().toPath().resolve("config.properties");
            if (java.nio.file.Files.exists(file)) {
                try (var in = java.nio.file.Files.newInputStream(file)) {
                    props.load(in);
                }
            }
        } catch (java.io.IOException e) {
            getLogger().warning("could not read config.properties: " + e.getMessage());
        }
        return PluginConfig.load(System.getenv(), props);
    }

    public String statusLine() {
        if (config == null) return "mc-ai-mcp: not configured";
        return "mc-ai-mcp: adapter=" + config.adapterId() + " url=" + config.connectorUrl();
    }

    public void reloadAdapterConfig() {
        config = loadAdapterConfig();
        getLogger().info("adapter config reloaded (restart server to reconnect with new values)");
    }

    @Override
    public void onDisable() {
        if (client != null) client.stop();
    }

    private void executeOp(String sessionId, JsonNode op) {
        long seq = op.path("seq").asLong();
        OpExecutor.Outcome outcome = executor.apply(op);
        client.sendAck(sessionId, seq, outcome.ok() ? "applied" : "rejected", outcome.reason());
    }
}
