package mcai.fabric;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import mcai.common.BudgetedDrain;
import mcai.common.FramePump;
import mcai.common.OpExecutor;
import mcai.common.PluginConfig;
import mcai.common.SnapshotRing;
import mcai.common.TemplateStore;
import mcai.connector.ConnectorClient;
import mcai.core.Rotation;
import mcai.core.WatermarkStore;
import mcai.core.ai.EffortMap;
import mcai.core.ai.HttpLlm;
import mcai.core.ai.PlanService;
import mcai.core.control.DeepRead;
import mcai.core.control.OpJournal;
import mcai.core.control.Providers;
import mcai.core.control.SessionRegistry;
import mcai.core.control.ToolRouter;
import mcai.core.mcp.McpHttpEndpoint;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.text.Text;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Data-plane mod. Runs embedded MCP mode and/or broker mode; direct-AI is opt-in. */
public final class FabricMod implements ModInitializer {
    public static final String VERSION = "0.18.0";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Logger LOG = LoggerFactory.getLogger("mc-ai-mcp");

    private volatile PluginConfig.Values config;
    private MinecraftServer server;
    private FabricWorldOps writer;
    private Providers.Deep deepReader;
    private Providers.MapRead mapReader;
    private Providers.Light lightReader;
    private OpExecutor executor;
    private ConnectorClient client;
    private McpHttpEndpoint embedded;
    private SessionRegistry registry;
    private OpJournal journal;
    private ToolRouter router;
    private final FramePump pump = new FramePump();
    private double tickMsAvg = 50.0;
    private long lastTickEnd;

    @Override
    public void onInitialize() {
        config = loadConfig();
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
            new FabricCommands(this).register(dispatcher));
        ServerLifecycleEvents.SERVER_STARTED.register(this::onServerStarted);
        ServerLifecycleEvents.SERVER_STOPPING.register(this::onServerStopping);
        ServerTickEvents.END_SERVER_TICK.register(this::onTickEnd);
        LOG.info("mc-ai-mcp {} (fabric) bootstrap - mode: {}", VERSION, modeLabel());
    }

    private void onServerStarted(MinecraftServer mc) {
        this.server = mc;
        if (!PluginConfig.usable(config)) {
            LOG.warn("mc-ai-mcp idle: set embedded-mcp=true or connector-url + adapter token "
                + "in config/mc-ai-mcp/config.properties");
            return;
        }
        Path base = baseDir();
        try {
            Files.createDirectories(base);
        } catch (IOException e) {
            LOG.error("cannot create config dir: {}", e.getClass().getSimpleName());
        }
        writer = new FabricWorldOps(mc.getOverworld());
        deepReader = buildDeepReader();
        mapReader = buildMapReader();
        lightReader = buildLightReader();
        executor = new OpExecutor(writer, new SnapshotRing(8), new TemplateStore(base.resolve("templates")));
        executor.setDeniedBlocks(config.deniedBlocks());
        registry = new SessionRegistry(256, 128, 256, config.lockTtlMinutes() * 60_000L);
        journal = new OpJournal();
        router = new ToolRouter(registry, journal,
            (sid, op, session) -> applyOp(sid, op),
            sid -> mc.execute(() -> drainWithBudget(sid)),
            this::heightmapNow,
            System::currentTimeMillis, config.fineEditMaxCalls(), ToolRouter.DEFAULT_BULK_CALL_CAP);
        router.setDeniedBlocks(config.deniedBlocks());
        router.setAccessMode(config.accessMode());
        router.setPlayerProvider(this::playersNow);
        router.setWorldProvider(this::worldNow);
        router.setCapabilities(writer.supportsEntityDecor(), writer.supportsBlockStates());
        router.setDeepReader(deepReader);
        router.setMapReader(mapReader);
        router.setLightReader(lightReader);
        router.setErrorProvider(executor::recentErrors);
        router.setRegistryProvider(this::registryIds);
        router.setActions(new FabricActions(() -> server), config.enableActions());
        router.setActionAudit(LOG::info);
        router.setPlanPrompt(this::sendPlanPrompt);
        router.setPlanAudit(LOG::info);
        for (String builtin : TemplateStore.BUILTINS) router.registerBuiltinTemplate(builtin);
        if (config.embeddedEnabled()) {
            try {
                startEmbedded();
            } catch (Exception e) {
                LOG.error("embedded MCP failed to start: {}", e.getClass().getSimpleName());
            }
        }
        if (PluginConfig.brokerConfigured(config)) startBroker();
        if ("direct".equalsIgnoreCase(config.aiMode())) {
            if (!config.embeddedEnabled()) {
                LOG.warn("ai-mode=direct requires embedded mode; direct-AI is idle");
            }
            if (PluginConfig.directAiEnabled(config)) {
                LOG.warn("DIRECT-AI MODE: api_key is stored in config/mc-ai-mcp/config.properties (plaintext)");
            }
        }
    }

    private void applyOp(String sid, OpJournal.JOp op) {
        ObjectNode frame = MAPPER.createObjectNode();
        frame.put("seq", op.seq());
        frame.put("type", op.type());
        frame.set("payload", op.payload());
        OpExecutor.Outcome outcome = executor.apply(frame);
        journal.ack(sid, op.seq(), outcome.ok() ? "applied" : "rejected", outcome.reason());
    }

    /** Shared budgeted drain: applies within BudgetMath caps, re-queues the rest. */
    private void drainWithBudget(String sid) {
        if (journal == null) return;
        try {
            registry.get(sid);
        } catch (RuntimeException e) {
            journal.cancelAll(sid);
            return;
        }
        BudgetedDrain.drain(journal, sid, tickMsAvg, config.opsPerTick(), config.msPerTick(),
            this::applyOp, s -> server.execute(() -> drainWithBudget(s)));
    }


    private java.util.List<java.util.Map<String, Object>> playersNow() {
        java.util.List<java.util.Map<String, Object>> out = new java.util.ArrayList<>();
        if (server == null) return out;
        for (net.minecraft.server.network.ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
            java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("name", p.getName().getString());
            row.put("dimension", "overworld");
            row.put("x", p.getX());
            row.put("y", p.getY());
            row.put("z", p.getZ());
            row.put("health", (double) p.getHealth());
            out.add(row);
        }
        return out;
    }

    private java.util.Map<String, Object> worldNow() {
        long time = 0L;
        boolean rain = false;
        if (server != null && server.getOverworld() != null) {
            time = server.getOverworld().getTimeOfDay();
            rain = server.getOverworld().isRaining();
        }
        java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("time", time);
        row.put("weather", rain ? "rain" : "clear");
        return row;
    }

    /** Block/entity/item/dimension catalog for search_registry (Registries hold the frozen runtime registries). */
    private java.util.List<String> registryIds(String kind) {
        java.util.List<String> out = new java.util.ArrayList<>();
        switch (kind == null ? "" : kind) {
            case "entity" -> {
                for (net.minecraft.entity.EntityType<?> type : net.minecraft.registry.Registries.ENTITY_TYPE) {
                    out.add(net.minecraft.registry.Registries.ENTITY_TYPE.getId(type).toString());
                }
            }
            case "item" -> {
                for (net.minecraft.item.Item item : net.minecraft.registry.Registries.ITEM) {
                    out.add(net.minecraft.registry.Registries.ITEM.getId(item).toString());
                }
            }
            case "dimension" -> {
                java.util.TreeSet<String> keys = new java.util.TreeSet<>(java.util.List.of(
                    "minecraft:overworld", "minecraft:the_nether", "minecraft:the_end"));
                MinecraftServer mc = server;
                if (mc != null) {
                    for (net.minecraft.server.world.ServerWorld world : mc.getWorlds()) {
                        keys.add(world.getRegistryKey().getValue().toString());
                    }
                }
                out.addAll(keys);
            }
            default -> {
                for (net.minecraft.block.Block block : net.minecraft.registry.Registries.BLOCK) {
                    out.add(net.minecraft.registry.Registries.BLOCK.getId(block).toString());
                }
            }
        }
        return out;
    }

    private Providers.Deep buildDeepReader() {
        DeepRead.Source src = writer::blockStateAt;
        return new Providers.Deep() {
            @Override
            public ObjectNode scan(int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                   boolean palette, boolean height) {
                return onServerThread(() -> DeepRead.scan(src, minX, minY, minZ, maxX, maxY, maxZ, palette, height));
            }

            @Override
            public ObjectNode block(int x, int y, int z) {
                return onServerThread(() -> DeepRead.blockJson(src, x, y, z));
            }

            @Override
            public ObjectNode verify(JsonNode cells) {
                return onServerThread(() -> DeepRead.verify(src, cells));
            }
        };
    }

    private Providers.MapRead buildMapReader() {
        DeepRead.Source src = writer::blockStateAt;
        return new Providers.MapRead() {
            @Override
            public ObjectNode findBlocks(int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                         List<String> ids) {
                return onServerThread(() -> DeepRead.find(src, minX, minY, minZ, maxX, maxY, maxZ, ids));
            }

            @Override
            public ObjectNode entities(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
                return onServerThread(() -> {
                    List<DeepRead.EntityRow> all = writer.entitiesInBox(minX, minY, minZ, maxX, maxY, maxZ);
                    List<DeepRead.EntityRow> rows = all.size() > DeepRead.ENTITY_LIMIT
                        ? all.subList(0, DeepRead.ENTITY_LIMIT) : all;
                    return DeepRead.entitiesReply(rows, all.size());
                });
            }

            @Override
            public ObjectNode biome(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
                return onServerThread(() -> DeepRead.biomeReply(
                    writer.biomeCounts(minX, minY, minZ, maxX, maxY, maxZ)));
            }
        };
    }

    private Providers.Light buildLightReader() {
        return (minX, minY, minZ, maxX, maxY, maxZ, threshold) ->
            onServerThread(() -> writer.lightScan(minX, minY, minZ, maxX, maxY, maxZ, threshold));
    }

    private ObjectNode onServerThread(Callable<ObjectNode> work) {
        CompletableFuture<ObjectNode> f = new CompletableFuture<>();
        server.execute(() -> {
            try {
                f.complete(work.call());
            } catch (Throwable t) {
                f.completeExceptionally(t);
            }
        });
        try {
            return f.get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("deep read unavailable");
        }
    }

    private void pumpFrames() {
        int remaining = pump.pump(tickMsAvg, config.opsPerTick(), config.msPerTick(), (sid, op) -> {
            OpExecutor.Outcome outcome = executor.apply(op);
            client.sendAck(sid, op.path("seq").asLong(), outcome.ok() ? "applied" : "rejected", outcome.reason());
        });
        if (remaining > 0) server.execute(this::pumpFrames);
    }

    /** Broker queue_control: park/clear this session's frames and journal ops. */
    private void applyControl(String sid, String action) {
        switch (action) {
            case "pause" -> {
                pump.pause(sid);
                if (journal != null) journal.pause(sid);
            }
            case "resume" -> {
                pump.resume(sid);
                if (journal != null) journal.resume(sid);
                server.execute(this::pumpFrames);
                if (journal != null) server.execute(() -> drainWithBudget(sid));
            }
            case "cancel" -> {
                pump.cancel(sid);
                if (journal != null) journal.cancelAll(sid);
            }
            default -> { }
        }
    }

    private List<String> heightmapNow(SessionRegistry.Session session) {
        var ext = session.extent();
        CompletableFuture<List<String>> f = new CompletableFuture<>();
        server.execute(() -> {
            try {
                f.complete(writer.heightmap(ext.x(), ext.z(), ext.dx(), ext.dz(), ext.y() + ext.dy() - 1));
            } catch (Throwable t) {
                f.completeExceptionally(t);
            }
        });
        try {
            return f.get(3, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("heightmap unavailable");
        }
    }

    private void onTickEnd(MinecraftServer mc) {
        long now = System.nanoTime();
        if (lastTickEnd > 0) {
            tickMsAvg = tickMsAvg * 0.9 + ((now - lastTickEnd) / 1_000_000.0) * 0.1;
        }
        lastTickEnd = now;
    }

    private void onServerStopping(MinecraftServer mc) {
        if (embedded != null) embedded.close();
        if (client != null) client.stop();
    }

    private void startEmbedded() throws IOException {
        String token = loadOrCreateToken();
        String host = config.embeddedHost();
        if (net.fabricmc.loader.api.FabricLoader.getInstance().getEnvironmentType() == net.fabricmc.api.EnvType.CLIENT && !isLoopback(host)) {
            LOG.warn("embedded MCP on a client must stay on loopback; forcing 127.0.0.1 (was {})", host);
            host = "127.0.0.1";
        }
        embedded = new McpHttpEndpoint(host, config.embeddedPort(), Set.of(token), router, VERSION);
        embedded.start();
        LOG.info("embedded MCP endpoint on http://{}:{}/mcp (token in config/mc-ai-mcp/mcp-token.txt)",
            host, embedded.port());
    }

    private static boolean isLoopback(String host) {
        if (host == null || host.isBlank()) return true;
        String h = host.trim().toLowerCase();
        return h.equals("127.0.0.1") || h.equals("localhost") || h.equals("::1");
    }

    private void startBroker() {
        WatermarkStore watermarks = new WatermarkStore(baseDir().resolve("watermarks.json"));
        client = new ConnectorClient(
            java.net.URI.create(config.connectorUrl()), config.adapterId(), config.adapterToken(),
            (sessionId, ops) -> {
                pump.push(sessionId, ops);
                server.execute(this::pumpFrames);
            },
            watermarks::snapshot,
            () -> tickMsAvg,
            () -> Math.min(20.0, tickMsAvg <= 0 ? 20.0 : 1000.0 / tickMsAvg),
            5000, 500, 30000);
        client.setHeightmapResponder((minX, minZ, dx, dz, maxY) -> writer.heightmap(minX, minZ, dx, dz, maxY));
        client.setPlayersResponder(this::playersNow);
        client.setWorldResponder(this::worldNow);
        client.setRegistryResponder(this::registryIds);
        client.setDeepResponder(deepReader);
        client.setMapResponder(mapReader);
        client.setLightResponder(lightReader);
        client.setActionsResponder(new FabricActions(() -> server), config.enableActions());
        client.setActionAudit(LOG::info);
        client.setCapabilities(writer.supportsEntityDecor(), writer.supportsBlockStates(), true);
        client.setControlHandler(this::applyControl);
        client.start();
        LOG.info("mc-ai-mcp broker adapter connected as {}", config.adapterId());
    }

    private String loadOrCreateToken() {
        try {
            Path file = baseDir().resolve("mcp-token.txt");
            if (Files.exists(file)) {
                String existing = Files.readString(file).trim();
                if (!existing.isEmpty()) return existing;
            }
            String token = newToken();
            Files.writeString(file, token + System.lineSeparator());
            LOG.info("generated new embedded MCP token file: {}", file);
            return token;
        } catch (IOException e) {
            throw new IllegalStateException("cannot read/create mcp-token.txt: " + e.getMessage());
        }
    }

    private static String newToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    public boolean isEmbedded() {
        return embedded != null;
    }

    public String embeddedBaseUrl() {
        return "http://" + config.embeddedHost() + ":" + embeddedPort() + "/mcp";
    }

    public int embeddedPort() {
        return embedded != null ? embedded.port() : config.embeddedPort();
    }

    public String embeddedToken() {
        try {
            return Files.readString(baseDir().resolve("mcp-token.txt")).trim();
        } catch (IOException e) {
            return "";
        }
    }

    /** Live rotation: the old token dies immediately; the new one is persisted. */
    public String rotateEmbeddedToken() {
        String token = newToken();
        try {
            Files.writeString(baseDir().resolve("mcp-token.txt"), token + System.lineSeparator());
        } catch (IOException e) {
            throw new IllegalStateException("cannot write mcp-token.txt: " + e.getMessage());
        }
        embedded.rotateToken(token);
        return token;
    }

    private Path baseDir() {
        return FabricLoader.getInstance().getConfigDir().resolve("mc-ai-mcp");
    }

    private PluginConfig.Values loadConfig() {
        Path file = baseDir().resolve("config.properties");
        Properties props = new Properties();
        if (Files.isRegularFile(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                props.load(in);
            } catch (IOException e) {
                LOG.warn("could not read config.properties: {}", e.getClass().getSimpleName());
            }
        }
        return PluginConfig.load(System.getenv(), props);
    }

    public void reloadAdapterConfig() {
        config = loadConfig();
        if (executor != null) executor.setDeniedBlocks(config.deniedBlocks());
        if (router != null) {
            router.setDeniedBlocks(config.deniedBlocks());
            router.setAccessMode(config.accessMode());
        }
        LOG.info("adapter config reloaded (restart server to reconnect with new values)");
    }

    public java.util.Set<String> deniedBlocks() {
        return config == null ? mcai.core.DeniedBlocks.DEFAULT : config.deniedBlocks();
    }

    public mcai.core.AccessMode accessMode() {
        return config == null ? mcai.core.AccessMode.DEVELOPMENT_DEFAULT : config.accessMode();
    }

    public String accessModeSource() {
        return config == null ? "default" : config.accessModeSource();
    }

    /** Persists access-mode, applies it live, and logs one audit line; returns the chat line. */
    public String saveAccessMode(mcai.core.AccessMode mode, String actor) {
        mcai.core.AccessMode old = router != null ? router.getAccessMode() : accessMode();
        try {
            Path dir = baseDir();
            Files.createDirectories(dir);
            Path file = dir.resolve("config.properties");
            Properties props = new Properties();
            if (Files.exists(file)) {
                try (InputStream in = Files.newInputStream(file)) {
                    props.load(in);
                }
            }
            props.setProperty(mcai.core.AccessMode.CONFIG_KEY, mode.id());
            try (var out = Files.newOutputStream(file)) {
                props.store(out, "mc-ai-mcp config (PRIVATE - may contain direct-AI api_key)");
            }
            reloadAdapterConfig();
            mcai.core.AccessMode effective = accessMode();
            LOG.info("access mode {} -> {} by {}", old.id(), effective.id(), actor);
            String line = "mc-ai-mcp: access mode = " + effective.id() + " (source: " + accessModeSource() + ")";
            if (effective != mode) line += " - MC_AI_ACCESS overrides config.properties";
            return line;
        } catch (IOException e) {
            return "mc-ai-mcp: failed to write config: " + e.getMessage();
        }
    }

    /** Persists denied-blocks and applies it live; returns null on success, else a chat line. */
    public String saveDeniedBlocks(java.util.Set<String> blocks) {
        try {
            Path dir = baseDir();
            Files.createDirectories(dir);
            Path file = dir.resolve("config.properties");
            Properties props = new Properties();
            if (Files.exists(file)) {
                try (InputStream in = Files.newInputStream(file)) {
                    props.load(in);
                }
            }
            props.setProperty(mcai.core.DeniedBlocks.CONFIG_KEY, mcai.core.DeniedBlocks.csv(blocks));
            try (var out = Files.newOutputStream(file)) {
                props.store(out, "mc-ai-mcp config (PRIVATE - may contain direct-AI api_key)");
            }
            reloadAdapterConfig();
            return null;
        } catch (IOException e) {
            return "mc-ai-mcp: failed to write config: " + e.getMessage();
        }
    }

    /** /aibuild plan approve|deny and the requester-accessible /aibuildplan: router enforces requester-or-op. */
    public String decidePlan(String actor, boolean op, String planId, boolean approve) {
        if (router == null) return "mc-ai-mcp: plans need embedded mode (embedded-mcp=true)";
        mcai.core.control.ToolRouter.Result r = approve
            ? router.approvePlan(planId, actor, op)
            : router.denyPlan(planId, actor, op);
        if (!r.ok()) return "mc-ai-mcp: " + r.code() + ": " + r.error();
        com.fasterxml.jackson.databind.JsonNode body = r.body();
        if (!approve) return "mc-ai-mcp: plan " + planId + " denied - nothing was built";
        int executed = body.path("executed").asInt(0);
        if ("executed".equals(body.path("status").asText())) {
            return "mc-ai-mcp: plan approved - executed " + executed + " ops, "
                + body.path("actions_executed").asInt(0) + " actions";
        }
        return "mc-ai-mcp: plan failed - executed " + executed + ", remaining "
            + body.path("remaining").asInt(0) + " (" + body.path("first_error").asText("") + ")";
    }

    /** askeverytime prompt (plain chat; clickable buttons need version-specific text APIs). */
    private boolean sendPlanPrompt(String playerName, String planId, String summary,
                                   int batches, int actions, long ttlSeconds) {
        if (server == null) return false;
        net.minecraft.server.network.ServerPlayerEntity player = server.getPlayerManager().getPlayer(playerName);
        if (player == null) return false;
        String text = summary.length() > 120 ? summary.substring(0, 120) + "..." : summary;
        String shortId = planId.substring(0, Math.min(8, planId.length()));
        server.execute(() -> {
            player.sendMessage(Text.literal("mc-ai-mcp: plan " + shortId + " - " + text));
            player.sendMessage(Text.literal("mc-ai-mcp: " + batches + " batch(es), " + actions
                + " action(s) - decide within " + ttlSeconds + "s"));
            player.sendMessage(Text.literal("mc-ai-mcp: /aibuildplan approve " + planId
                + "  |  /aibuildplan deny " + planId));
        });
        return true;
    }

    public String modeLabel() {
        if (config == null) return "unconfigured";
        if (config.connectorUrl() != null && !config.connectorUrl().isBlank()) {
            return "broker " + config.connectorUrl();
        }
        if (config.embeddedEnabled()) return "embedded :" + config.embeddedPort();
        if (!"off".equalsIgnoreCase(config.aiMode())) return "direct-ai " + config.aiMode();
        return "idle (configure config/mc-ai-mcp/config.properties)";
    }

    public String statusLine() {
        if (config == null) return "mc-ai-mcp: not configured";
        StringBuilder sb = new StringBuilder("mc-ai-mcp: adapter=").append(config.adapterId());
        if (embedded != null) sb.append(" embedded=http://").append(config.embeddedHost()).append(':')
            .append(embedded.port()).append("/mcp");
        if (client != null) sb.append(" broker=").append(config.connectorUrl());
        if ("idle (configure config/mc-ai-mcp/config.properties)".equals(modeLabel())) sb.append(" (idle)");
        return sb.toString();
    }

    /** Writes one ai-* key into config.properties; returns the display line for chat. */
    public String saveAiSetting(String key, String value) {
        String fileKey = "ai-" + key.replace('_', '-');
        try {
            Path dir = baseDir();
            Files.createDirectories(dir);
            Path file = dir.resolve("config.properties");
            Properties props = new Properties();
            if (Files.exists(file)) {
                try (InputStream in = Files.newInputStream(file)) {
                    props.load(in);
                }
            }
            props.setProperty(fileKey, value);
            try (var out = Files.newOutputStream(file)) {
                props.store(out, "mc-ai-mcp config (PRIVATE - may contain direct-AI api_key)");
            }
            reloadAdapterConfig();
            String display = key.equals("api_key")
                ? "****" + (value.length() >= 4 ? value.substring(value.length() - 4) : "")
                : value;
            return "mc-ai-mcp: " + fileKey + " = " + display;
        } catch (IOException e) {
            return "mc-ai-mcp: failed to write config: " + e.getMessage();
        }
    }

    public boolean directAiReady() {
        return router != null && PluginConfig.directAiEnabled(config);
    }

    /** Async plan->tool-calls for /aibuild build; guardrails apply via the router. */
    public void runDirectBuild(ServerCommandSource src, String prompt) {
        if (router == null) {
            src.sendFeedback(() -> Text.literal("mc-ai-mcp: direct-AI needs embedded mode (embedded-mcp=true)"), false);
            return;
        }
        if (!PluginConfig.directAiEnabled(config)) {
            src.sendFeedback(() -> Text.literal("mc-ai-mcp: direct-AI not configured. Use /aibuild ai mode direct, "
                + "then ai base_url / ai_api_key / ai_model (api_key is stored in plaintext config)."), false);
            return;
        }
        SessionRegistry.Session session = pickOrCreateAiSession();
        if (session == null) {
            src.sendFeedback(() -> Text.literal("mc-ai-mcp: could not reserve an AI build session (extent overlap)."), false);
            return;
        }
        src.sendFeedback(() -> Text.literal("mc-ai-mcp: planning with " + config.aiModel()
            + " (effort " + config.aiEffort() + ") ..."), false);
        CompletableFuture.runAsync(() -> {
            String summary;
            try {
                HttpLlm llm = new HttpLlm(config.aiBaseUrl(), config.aiApiKey(), config.aiModel(),
                    EffortMap.parse(config.aiEffort()));
                PlanService.PlanResult r = new PlanService(router, llm, 40).plan(prompt, session);
                summary = "planned " + r.ops() + " ops, queued " + r.tickets().size()
                    + ", rejected " + r.rejected().size();
                if (!r.rejected().isEmpty()) summary += " (first: " + r.rejected().get(0).code() + ")";
            } catch (IllegalStateException e) {
                summary = "plan failed: " + e.getMessage();
            } catch (Exception e) {
                summary = "plan failed: " + e.getClass().getSimpleName();
            }
            final String msg = "mc-ai-mcp: " + summary;
            server.execute(() -> src.sendFeedback(() -> Text.literal(msg), false));
        });
    }

    private SessionRegistry.Session pickOrCreateAiSession() {
        for (SessionRegistry.Session s : registry.list()) {
            if (s.name().startsWith("ai-")) return s;
        }
        for (int attempt = 0; attempt < 10; attempt++) {
            try {
                return registry.start(new SessionRegistry.StartInput("ai-build", config.adapterId(),
                    attempt * 64, 64, 0, Rotation.ZERO, 32, 16, 32, false, System.currentTimeMillis()));
            } catch (IllegalStateException ignored) {
                // try the next slot
            }
        }
        return null;
    }

    public MinecraftServer server() {
        return server;
    }
}
