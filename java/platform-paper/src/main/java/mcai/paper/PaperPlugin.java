package mcai.paper;

import com.fasterxml.jackson.databind.JsonNode;
import mcai.connector.ConnectorClient;
import mcai.core.WatermarkStore;
import org.bukkit.plugin.java.JavaPlugin;

/** Thin data-plane plugin: dials the MCP server, applies dispatched ops, acks results. */
public final class PaperPlugin extends JavaPlugin {
    private ConnectorClient client;
    private PaperWorldWriter writer;

    @Override
    public void onEnable() {
        String url = System.getenv("MC_AI_CONNECTOR_URL");
        String token = System.getenv("MC_AI_ADAPTER_TOKEN");
        String adapterId = System.getenv().getOrDefault("MC_AI_ADAPTER_ID", "paper-1");
        if (url == null || token == null) {
            getLogger().severe("MC_AI_CONNECTOR_URL / MC_AI_ADAPTER_TOKEN missing - disabling mc-ai-mcp");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        if (getServer().getWorlds().isEmpty()) {
            getLogger().severe("no worlds loaded - disabling mc-ai-mcp");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        writer = new PaperWorldWriter(getServer().getWorlds().get(0));
        WatermarkStore watermarks = new WatermarkStore(getDataFolder().toPath().resolve("watermarks.json"));
        client = new ConnectorClient(
            java.net.URI.create(url), adapterId, token,
            (sessionId, ops) -> getServer().getScheduler().runTask(this,
                () -> ops.forEach(op -> executeOp(sessionId, op))),
            watermarks::snapshot,
            org.bukkit.Bukkit::getAverageTickTime,
            () -> Math.min(20.0, org.bukkit.Bukkit.getTPS()[0]),
            5000, 500, 30000);
        client.start();
        getLogger().info("mc-ai-mcp adapter connected as " + adapterId);
    }

    @Override
    public void onDisable() {
        if (client != null) client.stop();
    }

    private void executeOp(String sessionId, JsonNode op) {
        long seq = op.path("seq").asLong();
        try {
            String type = op.path("type").asText();
            JsonNode payload = op.path("payload");
            boolean ok = switch (type) {
                case "fill_box" -> fillBox(payload);
                case "set_block" -> setBlock(payload);
                default -> true; // clone/paste/clear/save handled by later tasks
            };
            client.sendAck(sessionId, seq, ok ? "applied" : "rejected", ok ? null : "write_failed");
        } catch (RuntimeException e) {
            client.sendAck(sessionId, seq, "rejected", e.getClass().getSimpleName());
        }
    }

    private boolean fillBox(JsonNode payload) {
        JsonNode min = payload.path("box").path("min");
        JsonNode max = payload.path("box").path("max");
        return writer.fillBox(
            min.get(0).asInt(), min.get(1).asInt(), min.get(2).asInt(),
            max.get(0).asInt(), max.get(1).asInt(), max.get(2).asInt(),
            payload.path("block").asText()) > 0;
    }

    private boolean setBlock(JsonNode payload) {
        JsonNode pos = payload.path("pos");
        return writer.setBlock(pos.get(0).asInt(), pos.get(1).asInt(), pos.get(2).asInt(),
            payload.path("block").asText());
    }
}
