package mcai.paper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import mcai.connector.ConnectorClient;
import mcai.core.WatermarkStore;
import mcai.core.control.OpJournal;
import mcai.core.control.SessionRegistry;
import mcai.core.control.ToolRouter;
import mcai.core.mcp.McpHttpEndpoint;
import org.bukkit.plugin.java.JavaPlugin;

/** Data-plane plugin. Runs broker mode (WS connector) and/or embedded MCP mode. */
public final class PaperPlugin extends JavaPlugin {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ConnectorClient client;
    private PaperWorldWriter writer;
    private OpExecutor executor;
    private PluginConfig.Values config;
    private McpHttpEndpoint embedded;
    private SessionRegistry registry;
    private OpJournal journal;
    private ToolRouter router;

    @Override
    public void onEnable() {
        config = loadAdapterConfig();
        if (!PluginConfig.usable(config)) {
            getLogger().severe("Set MC_AI_EMBEDDED=true or MC_AI_CONNECTOR_URL+MC_AI_ADAPTER_TOKEN - disabling mc-ai-mcp");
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

        if (config.embeddedEnabled()) {
            try {
                startEmbedded();
            } catch (Exception e) {
                getLogger().severe("embedded MCP failed to start: " + e.getMessage());
                getServer().getPluginManager().disablePlugin(this);
                return;
            }
        }
        if (PluginConfig.brokerConfigured(config)) {
            startBroker();
        }
    }

    private void startEmbedded() throws Exception {
        registry = new SessionRegistry(256, 128, 256, config.lockTtlMinutes() * 60_000L);
        journal = new OpJournal();
        ToolRouter.Applier applier = (sid, op, session) -> {
            ObjectNode frame = MAPPER.createObjectNode();
            frame.put("seq", op.seq());
            frame.put("type", op.type());
            frame.set("payload", op.payload());
            OpExecutor.Outcome outcome = executor.apply(frame);
            journal.ack(sid, op.seq(), outcome.ok() ? "applied" : "rejected", outcome.reason());
        };
        ToolRouter.Drainer drainer = sid -> getServer().getScheduler().runTask(this, () -> router.drain(sid));
        ToolRouter.HeightmapProvider heightmap = session -> {
            var ext = session.extent();
            Future<List<String>> f = getServer().getScheduler().callSyncMethod(this,
                () -> writer.heightmap(ext.x(), ext.z(), ext.dx(), ext.dz(), ext.y() + ext.dy() - 1));
            try {
                return f.get(3, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException("heightmap unavailable");
            }
        };
        router = new ToolRouter(registry, journal, applier, drainer, heightmap,
            System::currentTimeMillis, config.fineEditMaxCalls(), 100_000);
        String token = loadOrCreateToken();
        embedded = new McpHttpEndpoint(config.embeddedHost(), config.embeddedPort(), Set.of(token), router,
            getPluginMeta().getVersion());
        embedded.start();
        getLogger().info("embedded MCP endpoint on http://" + config.embeddedHost() + ":" + embedded.port()
            + "/mcp (token in plugins/mc-ai-mcp/mcp-token.txt)");
    }

    private String loadOrCreateToken() {
        try {
            var dir = getDataFolder().toPath();
            java.nio.file.Files.createDirectories(dir);
            var file = dir.resolve("mcp-token.txt");
            if (java.nio.file.Files.exists(file)) {
                String existing = java.nio.file.Files.readString(file).trim();
                if (!existing.isEmpty()) return existing;
            }
            String token = newToken();
            java.nio.file.Files.writeString(file, token + System.lineSeparator());
            getLogger().info("generated new embedded MCP token file: " + file);
            return token;
        } catch (java.io.IOException e) {
            throw new IllegalStateException("cannot read/create mcp-token.txt: " + e.getMessage());
        }
    }

    private static String newToken() {
        byte[] bytes = new byte[32];
        new java.security.SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    public boolean isEmbedded() {
        return embedded != null;
    }

    public String embeddedBaseUrl() {
        return "http://" + config.embeddedHost() + ":" + embedded.port() + "/mcp";
    }

    public int embeddedPort() {
        return embedded != null ? embedded.port() : config.embeddedPort();
    }

    public String embeddedToken() {
        try {
            return java.nio.file.Files.readString(getDataFolder().toPath().resolve("mcp-token.txt")).trim();
        } catch (java.io.IOException e) {
            return "";
        }
    }

    /** Live rotation: old token dies immediately; new token persisted to the file. */
    public String rotateEmbeddedToken() {
        String token = newToken();
        try {
            java.nio.file.Files.writeString(getDataFolder().toPath().resolve("mcp-token.txt"),
                token + System.lineSeparator());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("cannot write mcp-token.txt: " + e.getMessage());
        }
        embedded.rotateToken(token);
        return token;
    }

    private void startBroker() {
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
        getLogger().info("mc-ai-mcp broker adapter connected as " + config.adapterId());
    }

    @Override
    public void onDisable() {
        if (embedded != null) embedded.close();
        if (client != null) client.stop();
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
        StringBuilder sb = new StringBuilder("mc-ai-mcp: adapter=").append(config.adapterId());
        if (embedded != null) sb.append(" embedded=http://").append(config.embeddedHost()).append(':').append(embedded.port()).append("/mcp");
        if (client != null) sb.append(" broker=").append(config.connectorUrl());
        return sb.toString();
    }

    public void reloadAdapterConfig() {
        config = loadAdapterConfig();
        getLogger().info("adapter config reloaded (restart server to reconnect with new values)");
    }

    private void executeOp(String sessionId, JsonNode op) {
        long seq = op.path("seq").asLong();
        OpExecutor.Outcome outcome = executor.apply(op);
        client.sendAck(sessionId, seq, outcome.ok() ? "applied" : "rejected", outcome.reason());
    }
}
