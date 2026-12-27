package mcai.paper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Future;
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
    private Providers.Deep deep;
    private Providers.MapRead mapReader;
    private Providers.Light lightReader;
    private PaperNbt nbtBridge;
    private final FramePump pump = new FramePump();
    /** Paper-only API probed once; Spigot falls back to our own EWMA tick timer. */
    private static final java.lang.reflect.Method AVG_TICK_METHOD = probeAvgTick();
    private double msptEwma = 50.0;
    private long lastTickNano;
    /** Folia runs regionised schedulers; BukkitScheduler#runTask is unsupported there. */
    private static final boolean FOLIA = probeFolia();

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
        registerAdminCommand();
        writer = new PaperWorldWriter(getServer().getWorlds().get(0));
        executor = new OpExecutor(writer, new SnapshotRing(8),
            new TemplateStore(getDataFolder().toPath().resolve("templates")));
        executor.setDeniedBlocks(config.deniedBlocks());
        deep = buildDeepReader();
        mapReader = buildMapReader();
        lightReader = buildLightReader();
        nbtBridge = new PaperNbt(writer.world(), config.deniedBlocks());
        getLogger().info("NBT read/write " + nbtBridge.status());

        if (config.embeddedEnabled()) {
            try {
                startEmbedded();
            } catch (Exception e) {
                getLogger().severe("embedded MCP failed to start: " + e.getMessage());
                getServer().getPluginManager().disablePlugin(this);
                return;
            }
        }
        if (FOLIA) {
            FoliaSched.startSampling(this, this::sampleTick);
        } else {
            getServer().getScheduler().runTaskTimer(this, this::sampleTick, 1L, 1L);
        }
        if (PluginConfig.brokerConfigured(config)) {
            if (FOLIA) {
                getLogger().warning("broker mode is not enabled on Folia yet; use embedded mode");
            } else {
                startBroker();
            }
        }
        if ("direct".equalsIgnoreCase(config.aiMode())) {
            if (!config.embeddedEnabled()) {
                getLogger().warning("ai-mode=direct requires embedded mode (MC_AI_EMBEDDED=true); direct-AI is idle.");
            }
            if (PluginConfig.directAiEnabled(config)) {
                getLogger().warning("DIRECT-AI MODE: api_key is stored in plugins/mc-ai-mcp/config.properties "
                    + "(plaintext). Prefer embedded+agent or broker mode for stronger key isolation.");
            }
        }
    }

    private void startEmbedded() throws Exception {
        registry = new SessionRegistry(256, 128, 256, config.lockTtlMinutes() * 60_000L);
        journal = new OpJournal();
        ToolRouter.Applier applier = (sid, op, session) -> applyOp(sid, op);
        ToolRouter.Drainer drainer = sid -> scheduleOnSessionRegion(sid, () -> drainWithBudget(sid), 0L);
        ToolRouter.HeightmapProvider heightmap = session -> {
            var ext = session.extent();
            if (FOLIA) {
                java.util.concurrent.CompletableFuture<List<String>> f = new java.util.concurrent.CompletableFuture<>();
                FoliaSched.runOnRegion(this, writer.world(),
                    Math.floorDiv(ext.x(), 16), Math.floorDiv(ext.z(), 16), () -> {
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
            Future<List<String>> f = getServer().getScheduler().callSyncMethod(this,
                () -> writer.heightmap(ext.x(), ext.z(), ext.dx(), ext.dz(), ext.y() + ext.dy() - 1));
            try {
                return f.get(3, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException("heightmap unavailable");
            }
        };
        router = new ToolRouter(registry, journal, applier, drainer, heightmap,
            System::currentTimeMillis, config.fineEditMaxCalls(), ToolRouter.DEFAULT_BULK_CALL_CAP);
        router.setDeniedBlocks(config.deniedBlocks());
        router.setAccessMode(config.accessMode());
        router.setPlayerProvider(this::playersNow);
        router.setWorldProvider(this::worldNow);
        router.setErrorProvider(executor::recentErrors);
        router.setCapabilities(writer.supportsEntityDecor(), writer.supportsBlockStates());
        router.setRegistryProvider(this::registryIds);
        if (deep != null) router.setDeepReader(deep);
        if (mapReader != null) router.setMapReader(mapReader);
        if (lightReader != null) router.setLightReader(lightReader);
        router.setEntityClear(buildEntityClear());
        if (nbtBridge != null && nbtBridge.available()) router.setNbt(nbtOnMainThread());
        if (writer.supportsBlockStates()) {
            router.setStateEditor(new Providers.BlockStates() {
                @Override
                public ObjectNode read(int x, int y, int z) {
                    return onMainThread(() -> DeepRead.blockJson(writer::blockStringAt, x, y, z));
                }

                @Override
                public ObjectNode describe(String blockId) {
                    return onMainThread(() -> PaperBlockStates.describe(blockId));
                }
            });
            router.setStateAudit(getLogger()::info);
        }
        if (!FOLIA) {
            router.setActions(new PaperActions(this), config.enableActions());
            router.setActionAudit(getLogger()::info);
        } else {
            getLogger().info("opt-in actions are not wired on Folia; the actions capability stays false");
        }
        router.setPlanPrompt(this::sendPlanPrompt);
        router.setPlanAudit(getLogger()::info);
        for (String builtin : TemplateStore.BUILTINS) router.registerBuiltinTemplate(builtin);
        String token = loadOrCreateToken();
        embedded = new McpHttpEndpoint(config.embeddedHost(), config.embeddedPort(), Set.of(token), router,
            version());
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
            (sessionId, ops) -> {
                pump.push(sessionId, ops);
                getServer().getScheduler().runTask(this, this::pumpFrames);
            },
            watermarks::snapshot,
            this::currentMspt,
            this::tpsFromMspt,
            5000, 500, 30000);
        client.setHeightmapResponder((minX, minZ, dx, dz, maxY) -> writer.heightmap(minX, minZ, dx, dz, maxY));
        client.setPlayersResponder(this::playersNow);
        client.setWorldResponder(this::worldNow);
        client.setRegistryResponder(this::registryIds);
        if (deep != null) client.setDeepResponder(deep);
        if (mapReader != null) client.setMapResponder(mapReader);
        if (lightReader != null) client.setLightResponder(lightReader);
        if (nbtBridge != null && nbtBridge.available()) {
            client.setNbtResponder(nbtOnMainThread());
            client.setSessionLookup(registry::get);
        }
        if (!FOLIA) {
            client.setActionsResponder(new PaperActions(this), config.enableActions());
            client.setActionAudit(getLogger()::info);
        }
        client.setCapabilities(writer.supportsEntityDecor(), writer.supportsBlockStates(), true);
        client.setControlHandler(this::applyControl);
        client.start();
        getLogger().info("mc-ai-mcp broker adapter connected as " + config.adapterId());
    }

    /**
     * Deep reads (scan_region/get_block/verify_plan) marshal to the main thread.
     * Folia regionised schedulers need a per-region variant; unsupported for now.
     */
    private Providers.Deep buildDeepReader() {
        if (FOLIA) return null;
        DeepRead.Source src = writer::blockStringAt;
        return new Providers.Deep() {
            @Override
            public ObjectNode scan(int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                   boolean palette, boolean height) {
                return onMainThread(() -> DeepRead.scan(src, minX, minY, minZ, maxX, maxY, maxZ, palette, height));
            }

            @Override
            public ObjectNode block(int x, int y, int z) {
                return onMainThread(() -> DeepRead.blockJson(src, x, y, z));
            }

            @Override
            public ObjectNode verify(JsonNode cells) {
                return onMainThread(() -> DeepRead.verify(src, cells));
            }
        };
    }

    /** Light scans (scan_light) marshal to the main thread; Folia has no provider yet. */
    private Providers.Light buildLightReader() {
        if (FOLIA) return null;
        org.bukkit.World world = getServer().getWorlds().get(0);
        return (minX, minY, minZ, maxX, maxY, maxZ, threshold) -> onMainThread(() -> {
            for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
                for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                    if (!world.isChunkLoaded(cx, cz)) world.getChunkAt(cx, cz);
                }
            }
            DeepRead.LightSource src = (x, y, z) -> {
                org.bukkit.block.Block b = world.getBlockAt(x, y, z);
                int blockLight = b.getLightFromBlocks();
                int skyLight = b.getLightFromSky();
                return new DeepRead.LightSample(blockLight, skyLight, Math.max(blockLight, skyLight));
            };
            return DeepRead.light(src, minX, minY, minZ, maxX, maxY, maxZ, threshold);
        });
    }

    /**
     * Biome key via reflection: org.bukkit.block.Biome is a class in the 1.21.1
     * compile API but an interface on 1.21.3+ servers (class -> interface breaks
     * direct getKey() calls with IncompatibleClassChangeError).
     */
    private static String biomeKey(org.bukkit.World world, int x, int y, int z) {
        Object biome = world.getBiome(x, y, z);
        try {
            Object key = biome.getClass().getMethod("getKey").invoke(biome);
            if (key != null) return key.toString();
        } catch (ReflectiveOperationException ignored) {
            // fall through to the enum-name form
        }
        String name = String.valueOf(biome);
        return name.contains(":") ? name : "minecraft:" + name.toLowerCase(java.util.Locale.ROOT);
    }

    private ObjectNode onMainThread(java.util.concurrent.Callable<ObjectNode> work) {
        try {
            Future<ObjectNode> f = getServer().getScheduler().callSyncMethod(this, work);
            return f.get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw mainThreadFailure(e);
        }
    }

    /** Preserves adapter NbtError code/message across the scheduler's ExecutionException wrapper. */
    static RuntimeException mainThreadFailure(Exception e) {
        Throwable t = e;
        while (t != null) {
            if (t instanceof mcai.core.control.NbtOps.NbtError nbt) return nbt;
            t = t.getCause();
        }
        return new IllegalStateException("deep read unavailable");
    }

    /** NBT read/write marshalled to the main thread (NMS handles are not thread-safe). */
    private Providers.Nbt nbtOnMainThread() {
        PaperNbt bridge = nbtBridge;
        return new Providers.Nbt() {
            @Override
            public ObjectNode read(mcai.core.control.NbtOps.Target target, String path,
                                   SessionRegistry.Session session) {
                return onMainThread(() -> bridge.read(target, path, session));
            }

            @Override
            public ObjectNode write(mcai.core.control.NbtOps.Target target, String snbt, boolean merge,
                                    SessionRegistry.Session session) {
                return onMainThread(() -> bridge.write(target, snbt, merge, session));
            }
        };
    }

    /** Entity cleanup (clear_entities) marshalled to the main thread. */
    private Providers.EntityClear buildEntityClear() {
        if (FOLIA) return null;
        org.bukkit.World world = getServer().getWorlds().get(0);
        return (minX, minY, minZ, maxX, maxY, maxZ, types, includeNamed, limit) -> onMainThread(() -> {
            for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
                for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                    if (!world.isChunkLoaded(cx, cz)) world.getChunkAt(cx, cz);
                }
            }
            java.util.Map<String, Integer> byType = new java.util.LinkedHashMap<>();
            int removed = 0;
            boolean truncated = false;
            for (org.bukkit.entity.Entity e : world.getEntities()) {
                if (e instanceof org.bukkit.entity.Player) continue;
                org.bukkit.Location loc = e.getLocation();
                int bx = loc.getBlockX();
                int by = loc.getBlockY();
                int bz = loc.getBlockZ();
                if (bx < minX || bx > maxX || by < minY || by > maxY || bz < minZ || bz > maxZ) continue;
                String type = e.getType().getKey().toString();
                if (!types.contains(type)) continue;
                if (!includeNamed && e.getCustomName() != null) continue;
                if (removed >= limit) {
                    truncated = true;
                    continue;
                }
                e.remove();
                removed++;
                byType.merge(type, 1, Integer::sum);
            }
            ObjectNode out = MAPPER.createObjectNode();
            out.put("removed", removed);
            ObjectNode bt = out.putObject("by_type");
            byType.forEach(bt::put);
            out.put("truncated", truncated);
            return out;
        });
    }

    /** Box map reads (find_blocks/get_entities/get_biome) marshalled to the main thread. */
    private Providers.MapRead buildMapReader() {
        if (FOLIA) return null;
        org.bukkit.World world = getServer().getWorlds().get(0);
        DeepRead.Source src = writer::blockStringAt;
        return new Providers.MapRead() {
            @Override
            public ObjectNode findBlocks(int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                         java.util.List<String> ids) {
                return onMainThread(() -> DeepRead.find(src, minX, minY, minZ, maxX, maxY, maxZ, ids));
            }

            @Override
            public ObjectNode entities(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
                return onMainThread(() -> {
                    // Entity lists only cover loaded chunks; without players the server
                    // unloads the build area within seconds. Load the box chunks first
                    // (block reads via getBlockAt already do the same).
                    for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
                        for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                            if (!world.isChunkLoaded(cx, cz)) world.getChunkAt(cx, cz);
                        }
                    }
                    java.util.List<DeepRead.EntityRow> rows = new java.util.ArrayList<>();
                    int total = 0;
                    for (org.bukkit.entity.Entity e : world.getEntities()) {
                        if (e instanceof org.bukkit.entity.Player) continue;
                        org.bukkit.Location loc = e.getLocation();
                        int bx = loc.getBlockX();
                        int by = loc.getBlockY();
                        int bz = loc.getBlockZ();
                        if (bx < minX || bx > maxX || by < minY || by > maxY || bz < minZ || bz > maxZ) continue;
                        total++;
                        if (rows.size() < DeepRead.ENTITY_LIMIT) {
                            rows.add(new DeepRead.EntityRow(e.getType().getKey().toString(),
                                e.getUniqueId().toString(), bx, by, bz));
                        }
                    }
                    return DeepRead.entitiesReply(rows, total);
                });
            }

            @Override
            public ObjectNode biome(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
                return onMainThread(() -> {
                    java.util.Map<String, Integer> counts = new java.util.HashMap<>();
                    int y = Math.max(world.getMinHeight(),
                        Math.min(world.getMaxHeight() - 1, minY + (maxY - minY) / 2));
                    for (int x = minX; x <= maxX; x++) {
                        for (int z = minZ; z <= maxZ; z++) {
                            String id = biomeKey(world, x, y, z);
                            counts.merge(id, 1, Integer::sum);
                        }
                    }
                    return DeepRead.biomeReply(counts);
                });
            }
        };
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
        if (executor != null) executor.setDeniedBlocks(config.deniedBlocks());
        if (router != null) {
            router.setDeniedBlocks(config.deniedBlocks());
            router.setAccessMode(config.accessMode());
        }
        getLogger().info("adapter config reloaded (restart server to reconnect with new values)");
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
            var dir = getDataFolder().toPath();
            java.nio.file.Files.createDirectories(dir);
            var file = dir.resolve("config.properties");
            java.util.Properties props = new java.util.Properties();
            if (java.nio.file.Files.exists(file)) {
                try (var in = java.nio.file.Files.newInputStream(file)) {
                    props.load(in);
                }
            }
            props.setProperty(mcai.core.AccessMode.CONFIG_KEY, mode.id());
            try (var out = java.nio.file.Files.newOutputStream(file)) {
                props.store(out, "mc-ai-mcp config (PRIVATE - may contain direct-AI api_key)");
            }
            reloadAdapterConfig();
            mcai.core.AccessMode effective = accessMode();
            getLogger().info("access mode " + old.id() + " -> " + effective.id() + " by " + actor);
            String line = "mc-ai-mcp: access mode = " + effective.id() + " (source: " + accessModeSource() + ")";
            if (effective != mode) line += " - MC_AI_ACCESS overrides config.properties";
            return line;
        } catch (java.io.IOException e) {
            return "mc-ai-mcp: failed to write config: " + e.getMessage();
        }
    }

    /** Persists denied-blocks and applies it live; returns null on success, else a chat line. */
    public String saveDeniedBlocks(java.util.Set<String> blocks) {
        try {
            var dir = getDataFolder().toPath();
            java.nio.file.Files.createDirectories(dir);
            var file = dir.resolve("config.properties");
            java.util.Properties props = new java.util.Properties();
            if (java.nio.file.Files.exists(file)) {
                try (var in = java.nio.file.Files.newInputStream(file)) {
                    props.load(in);
                }
            }
            props.setProperty(mcai.core.DeniedBlocks.CONFIG_KEY, mcai.core.DeniedBlocks.csv(blocks));
            try (var out = java.nio.file.Files.newOutputStream(file)) {
                props.store(out, "mc-ai-mcp config (PRIVATE - may contain direct-AI api_key)");
            }
            reloadAdapterConfig();
            return null;
        } catch (java.io.IOException e) {
            return "mc-ai-mcp: failed to write config: " + e.getMessage();
        }
    }

    /** Writes one ai-* key into config.properties; returns the display line for chat. */
    public String saveAiSetting(String key, String value) {
        String fileKey = "ai-" + key.replace('_', '-');
        try {
            var dir = getDataFolder().toPath();
            java.nio.file.Files.createDirectories(dir);
            var file = dir.resolve("config.properties");
            java.util.Properties props = new java.util.Properties();
            if (java.nio.file.Files.exists(file)) {
                try (var in = java.nio.file.Files.newInputStream(file)) {
                    props.load(in);
                }
            }
            props.setProperty(fileKey, value);
            try (var out = java.nio.file.Files.newOutputStream(file)) {
                props.store(out, "mc-ai-mcp config (PRIVATE - may contain direct-AI api_key)");
            }
            reloadAdapterConfig();
            String display = key.equals("api_key")
                ? "****" + (value.length() >= 4 ? value.substring(value.length() - 4) : "")
                : value;
            return "mc-ai-mcp: " + fileKey + " = " + display;
        } catch (java.io.IOException e) {
            return "mc-ai-mcp: failed to write config: " + e.getMessage();
        }
    }

    public boolean directAiReady() {
        return router != null && PluginConfig.directAiEnabled(config);
    }

    /** Async plan->tool-calls for /aibuild build; guardrails apply via the router. */
    public void runDirectBuild(org.bukkit.command.CommandSender sender, String prompt) {
        if (router == null) {
            sender.sendMessage("mc-ai-mcp: direct-AI needs embedded mode (MC_AI_EMBEDDED=true)");
            return;
        }
        if (!PluginConfig.directAiEnabled(config)) {
            sender.sendMessage("mc-ai-mcp: direct-AI not configured. Use /aibuild ai mode direct, "
                + "then ai base_url / ai_api_key / ai_model (warning: api_key is stored in plaintext config).");
            return;
        }
        SessionRegistry.Session session = pickOrCreateAiSession();
        if (session == null) {
            sender.sendMessage("mc-ai-mcp: could not reserve an AI build session (extent overlap).");
            return;
        }
        sender.sendMessage("mc-ai-mcp: planning with " + config.aiModel() + " (effort " + config.aiEffort() + ") ...");
        final boolean approval = config.aiApproval();
        final String owner = ownerKey(sender);
        getServer().getScheduler().runTaskAsynchronously(this, () -> {
            String summary = null;
            PlanApprovals.Pending pending = null;
            try {
                HttpLlm llm = new HttpLlm(config.aiBaseUrl(), config.aiApiKey(), config.aiModel(),
                    EffortMap.parse(config.aiEffort()));
                if (approval) {
                    String reply = llm.complete(PlanDraft.systemPrompt(PLAN_MAX_OPS),
                        PlanDraft.userPrompt(prompt, session.x(), session.y(), session.z(),
                            session.dx(), session.dy(), session.dz()));
                    PlanDraft.Draft draft = PlanDraft.parse(reply, PLAN_MAX_OPS);
                    if (draft.steps().isEmpty() && draft.disallowed() > 0) {
                        summary = "plan failed: no allowed ops (" + draft.disallowed()
                            + " rejected: tool_not_allowed)";
                    } else if (draft.steps().isEmpty()) {
                        summary = "plan failed: empty plan";
                    } else {
                        PlanDraft.Summary s = PlanDraft.summarize(draft.steps(), draft.entityOps());
                        pending = new PlanApprovals.Pending(owner, session.id(), draft.steps(), s,
                            draft.disallowed(), System.currentTimeMillis() + PlanApprovals.TTL_MS);
                    }
                } else {
                    PlanService.PlanResult r = new PlanService(router, llm, PLAN_MAX_OPS).plan(prompt, session);
                    summary = "planned " + r.ops() + " ops, queued " + r.tickets().size()
                        + ", rejected " + r.rejected().size();
                    if (!r.rejected().isEmpty()) summary += " (first: " + r.rejected().get(0).code() + ")";
                }
            } catch (IllegalStateException e) {
                summary = "plan failed: " + e.getMessage();
            } catch (Exception e) {
                summary = "plan failed: " + e.getClass().getSimpleName();
            }
            final String msg = summary;
            final PlanApprovals.Pending p = pending;
            getServer().getScheduler().runTask(this, () -> {
                if (p != null) offerPreview(sender, p);
                else sender.sendMessage("mc-ai-mcp: " + msg);
            });
        });
    }

    private static final int PLAN_MAX_OPS = 40;
    public static final String CONSOLE_OWNER = "console";
    private final PlanApprovals approvals = new PlanApprovals();

    private static String ownerKey(org.bukkit.command.CommandSender sender) {
        return sender instanceof org.bukkit.entity.Player p ? p.getUniqueId().toString() : CONSOLE_OWNER;
    }

    /** Shows the plan preview + Accept/Cancel UX, then arms the 60s auto-cancel. */
    private void offerPreview(org.bukkit.command.CommandSender sender, PlanApprovals.Pending pending) {
        approvals.offer(pending);
        for (String line : PlanDraft.previewLines(pending.summary())) sender.sendMessage(line);
        if (pending.disallowed() > 0) {
            sender.sendMessage("mc-ai-mcp: " + pending.disallowed()
                + " ops use tools outside the plan allowlist and will be rejected on accept");
        }
        if (sender instanceof org.bukkit.entity.Player player && player.isOnline()) {
            sendPlanButtons(player);
        } else {
            sender.sendMessage("mc-ai-mcp: /aibuild plan accept | /aibuild plan cancel (auto-cancel in 60s)");
        }
        Runnable timeout = () -> {
            if (!approvals.expireIfCurrent(pending.owner(), pending)) return;
            if (!(sender instanceof org.bukkit.entity.Player player) || player.isOnline()) {
                sender.sendMessage("mc-ai-mcp: plan timed out (60s) - cancelled, no world changes");
            }
        };
        if (FOLIA) {
            FoliaSched.runDelayedGlobal(this, timeout, PlanApprovals.TTL_MS / 50L);
        } else {
            getServer().getScheduler().runTaskLater(this, timeout, PlanApprovals.TTL_MS / 50L);
        }
    }

    private static void sendPlanButtons(org.bukkit.entity.Player player) {
        net.md_5.bungee.api.chat.TextComponent accept = new net.md_5.bungee.api.chat.TextComponent("[ACCEPT]");
        accept.setColor(net.md_5.bungee.api.ChatColor.GREEN);
        accept.setBold(true);
        accept.setClickEvent(new net.md_5.bungee.api.chat.ClickEvent(
            net.md_5.bungee.api.chat.ClickEvent.Action.RUN_COMMAND, "/aibuild plan accept"));
        accept.setHoverEvent(new net.md_5.bungee.api.chat.HoverEvent(
            net.md_5.bungee.api.chat.HoverEvent.Action.SHOW_TEXT,
            new net.md_5.bungee.api.chat.ComponentBuilder("build this plan now").create()));
        net.md_5.bungee.api.chat.TextComponent cancel = new net.md_5.bungee.api.chat.TextComponent("[CANCEL]");
        cancel.setColor(net.md_5.bungee.api.ChatColor.RED);
        cancel.setBold(true);
        cancel.setClickEvent(new net.md_5.bungee.api.chat.ClickEvent(
            net.md_5.bungee.api.chat.ClickEvent.Action.RUN_COMMAND, "/aibuild plan cancel"));
        cancel.setHoverEvent(new net.md_5.bungee.api.chat.HoverEvent(
            net.md_5.bungee.api.chat.HoverEvent.Action.SHOW_TEXT,
            new net.md_5.bungee.api.chat.ComponentBuilder("discard this plan").create()));
        net.md_5.bungee.api.chat.TextComponent sep = new net.md_5.bungee.api.chat.TextComponent("mc-ai-mcp: ");
        sep.setColor(net.md_5.bungee.api.ChatColor.GRAY);
        player.spigot().sendMessage(sep, accept,
            new net.md_5.bungee.api.chat.TextComponent("  "), cancel,
            new net.md_5.bungee.api.chat.TextComponent("  (auto-cancel 60s)"));
    }

    /** True while the player still has a pending submit_plan (Brigadier root predicate). */
    public boolean hasPendingPlanFor(String playerName) {
        return router != null && router.hasPendingRequester(playerName);
    }

    /** /aibuild plan approve|deny <plan_id> — requester or op only (router enforces). */
    public void decidePendingPlan(org.bukkit.command.CommandSender sender, String planId, boolean approve) {
        if (router == null) {
            sender.sendMessage("mc-ai-mcp: plans need embedded mode (MC_AI_EMBEDDED=true)");
            return;
        }
        boolean op = !(sender instanceof org.bukkit.entity.Player)
            || sender.isOp() || sender.hasPermission(Commands.PERMISSION);
        String actor = sender instanceof org.bukkit.entity.Player player ? player.getName() : "console";
        ToolRouter.Result r = approve
            ? router.approvePlan(planId, actor, op)
            : router.denyPlan(planId, actor, op);
        if (!r.ok()) {
            sender.sendMessage("mc-ai-mcp: " + r.code() + ": " + r.error());
            return;
        }
        com.fasterxml.jackson.databind.JsonNode body = r.body();
        if (!approve) {
            sender.sendMessage("mc-ai-mcp: plan " + planId + " denied - nothing was built");
            return;
        }
        int executed = body.path("executed").asInt(0);
        if ("executed".equals(body.path("status").asText())) {
            sender.sendMessage("mc-ai-mcp: plan approved - executed " + executed + " ops, "
                + body.path("actions_executed").asInt(0) + " actions");
        } else {
            sender.sendMessage("mc-ai-mcp: plan failed - executed " + executed + ", remaining "
                + body.path("remaining").asInt(0) + " (" + body.path("first_error").asText("") + ")");
        }
    }

    /** askeverytime chat prompt with ACCEPT/DENY buttons to the requesting player. */
    private boolean sendPlanPrompt(String playerName, String planId, String summary,
                                   int batches, int actions, long ttlSeconds) {
        org.bukkit.entity.Player player = getServer().getPlayerExact(playerName);
        if (player == null || !player.isOnline()) return false;
        String text = summary.length() > 120 ? summary.substring(0, 120) + "..." : summary;
        String shortId = planId.substring(0, Math.min(8, planId.length()));
        Runnable task = () -> {
            if (!player.isOnline()) return;
            net.md_5.bungee.api.chat.TextComponent head = new net.md_5.bungee.api.chat.TextComponent(
                "mc-ai-mcp: plan " + shortId + " - " + text);
            head.setColor(net.md_5.bungee.api.ChatColor.GOLD);
            net.md_5.bungee.api.chat.TextComponent info = new net.md_5.bungee.api.chat.TextComponent(
                "mc-ai-mcp: " + batches + " batch(es), " + actions + " action(s) - decide within " + ttlSeconds + "s");
            info.setColor(net.md_5.bungee.api.ChatColor.GRAY);
            net.md_5.bungee.api.chat.TextComponent accept = new net.md_5.bungee.api.chat.TextComponent("[ACCEPT]");
            accept.setColor(net.md_5.bungee.api.ChatColor.GREEN);
            accept.setBold(true);
            accept.setClickEvent(new net.md_5.bungee.api.chat.ClickEvent(
                net.md_5.bungee.api.chat.ClickEvent.Action.RUN_COMMAND, "/aibuild plan approve " + planId));
            accept.setHoverEvent(new net.md_5.bungee.api.chat.HoverEvent(
                net.md_5.bungee.api.chat.HoverEvent.Action.SHOW_TEXT,
                new net.md_5.bungee.api.chat.ComponentBuilder("run this plan now (server-side)").create()));
            net.md_5.bungee.api.chat.TextComponent deny = new net.md_5.bungee.api.chat.TextComponent("[DENY]");
            deny.setColor(net.md_5.bungee.api.ChatColor.RED);
            deny.setBold(true);
            deny.setClickEvent(new net.md_5.bungee.api.chat.ClickEvent(
                net.md_5.bungee.api.chat.ClickEvent.Action.RUN_COMMAND, "/aibuild plan deny " + planId));
            deny.setHoverEvent(new net.md_5.bungee.api.chat.HoverEvent(
                net.md_5.bungee.api.chat.HoverEvent.Action.SHOW_TEXT,
                new net.md_5.bungee.api.chat.ComponentBuilder("discard this plan").create()));
            net.md_5.bungee.api.chat.TextComponent sep = new net.md_5.bungee.api.chat.TextComponent("  ");
            player.spigot().sendMessage(head);
            player.spigot().sendMessage(info);
            player.spigot().sendMessage(sep, accept, sep, deny,
                new net.md_5.bungee.api.chat.TextComponent("  (or /aibuild plan approve|deny " + planId + ")"));
        };
        if (FOLIA) {
            FoliaSched.runDelayedGlobal(this, task, 1L);
        } else {
            getServer().getScheduler().runTask(this, task);
        }
        return true;
    }

    /** Click or /aibuild plan accept|cancel: resolves only the caller's own plan. */
    public void decidePlan(org.bukkit.command.CommandSender sender, boolean accept) {        if (router == null) {
            sender.sendMessage("mc-ai-mcp: plans need embedded mode (MC_AI_EMBEDDED=true)");
            return;
        }
        PlanApprovals.Decision d = approvals.take(ownerKey(sender), System.currentTimeMillis());
        switch (d.status()) {
            case NONE -> sender.sendMessage("mc-ai-mcp: no pending plan (start one with /aibuild build \"...\")");
            case EXPIRED -> sender.sendMessage("mc-ai-mcp: plan expired (60s) - nothing was built");
            case OK -> {
                if (!accept) {
                    sender.sendMessage("mc-ai-mcp: plan cancelled - nothing was built");
                    return;
                }
                int queued = 0;
                String firstCode = null;
                for (PlanDraft.Step step : d.plan().steps()) {
                    ObjectNode args = step.args().deepCopy();
                    args.put("session_id", d.plan().sessionId());
                    ToolRouter.Result r = router.handle(step.tool(), args);
                    if (r.ok()) queued++;
                    else if (firstCode == null) firstCode = r.code();
                }
                int rejected = d.plan().steps().size() - queued + d.plan().disallowed();
                String msg = "mc-ai-mcp: building - queued " + queued + ", rejected " + rejected;
                if (firstCode != null) msg += " (first: " + firstCode + ")";
                sender.sendMessage(msg);
            }
        }
    }

    /** Test hook: injects a deterministic 2-op demo plan through the approval flow (no LLM). */
    public void runDemoPlan(org.bukkit.command.CommandSender sender) {
        if (router == null) {
            sender.sendMessage("mc-ai-mcp: plans need embedded mode (MC_AI_EMBEDDED=true)");
            return;
        }
        SessionRegistry.Session session = pickOrCreateAiSession();
        if (session == null) {
            sender.sendMessage("mc-ai-mcp: could not reserve an AI build session (extent overlap).");
            return;
        }
        int x = session.x() + 28;
        int y = session.y() + 14;
        int z = session.z() + 28;
        ObjectNode fill = MAPPER.createObjectNode();
        ObjectNode box = fill.putObject("box");
        box.putArray("min").add(x).add(y).add(z);
        box.putArray("max").add(x + 1).add(y).add(z + 1);
        fill.put("block", "minecraft:stone");
        ObjectNode single = MAPPER.createObjectNode();
        single.putArray("pos").add(x).add(y + 1).add(z);
        single.put("block", "minecraft:gold_block");
        List<PlanDraft.Step> steps = List.of(
            new PlanDraft.Step("fill_box", fill),
            new PlanDraft.Step("set_block", single));
        PlanDraft.Summary summary = PlanDraft.summarize(steps, 0);
        PlanApprovals.Pending pending = new PlanApprovals.Pending(ownerKey(sender), session.id(),
            steps, summary, 0, System.currentTimeMillis() + PlanApprovals.TTL_MS);
        sender.sendMessage("mc-ai-mcp: demo plan injected (no LLM) - approval flow test");
        offerPreview(sender, pending);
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

    /** Bukkit-common version string (works on Paper and Spigot). */
    public String version() {
        return getDescription().getVersion();
    }

    /** TPS derived from current MSPT so the plugin runs on Spigot too. */
    private double tpsFromMspt() {
        double mspt = currentMspt();
        return mspt <= 0 ? 20.0 : Math.min(20.0, 1000.0 / mspt);
    }

    private static java.lang.reflect.Method probeAvgTick() {
        try {
            return org.bukkit.Bukkit.class.getMethod("getAverageTickTime");
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    /** Paper reports MSPT; Spigot uses our own scheduler EWMA (Spigot has no such method). */
    private double currentMspt() {
        if (AVG_TICK_METHOD != null) {
            try {
                return ((Number) AVG_TICK_METHOD.invoke(null)).doubleValue();
            } catch (ReflectiveOperationException ignored) {
                // fall through to EWMA
            }
        }
        return msptEwma;
    }

    /**
     * Paper/Folia forbid getCommand() for Paper plugins; they use the Brigadier
     * lifecycle API. Spigot keeps the classic plugin.yml executor path.
     */
    private void registerAdminCommand() {
        if (!probeLifecycle()) {
            var command = getCommand("aibuild");
            if (command != null) {
                Commands executor = new Commands(this);
                command.setExecutor(executor);
                command.setTabCompleter(executor);
            }
            return;
        }
        // Isolated so Spigot never links Paper-only lifecycle classes.
        try {
            Class.forName("mcai.paper.PaperCommandsRegistrar")
                .getMethod("register", PaperPlugin.class)
                .invoke(null, this);
        } catch (ReflectiveOperationException e) {
            getLogger().warning("failed to register Brigadier command: " + e.getClass().getSimpleName());
        }
    }

    private static boolean probeLifecycle() {
        try {
            org.bukkit.plugin.java.JavaPlugin.class.getMethod("getLifecycleManager");
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    private static boolean probeFolia() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /** Routes world-touching work to the owning region on Folia; Bukkit scheduler elsewhere. */
    private void scheduleOnSessionRegion(String sid, Runnable task, long delayTicks) {
        if (!FOLIA) {
            if (delayTicks <= 0) getServer().getScheduler().runTask(this, task);
            else getServer().getScheduler().runTaskLater(this, task, delayTicks);
            return;
        }
        SessionRegistry.Session s = registry.get(sid);
        var ext = s.extent();
        int cx = Math.floorDiv(ext.x(), 16);
        int cz = Math.floorDiv(ext.z(), 16);
        if (delayTicks <= 0) {
            FoliaSched.runOnRegion(this, writer.world(), cx, cz, task);
        } else {
            FoliaSched.runOnRegionDelayed(this, writer.world(), cx, cz, task, delayTicks);
        }
    }

    private void sampleTick() {
        long now = System.nanoTime();
        if (lastTickNano > 0) {
            double ms = (now - lastTickNano) / 1_000_000.0;
            msptEwma = msptEwma * 0.9 + ms * 0.1;
        }
        lastTickNano = now;
    }

    private void executeOp(String sessionId, JsonNode op) {
        long seq = op.path("seq").asLong();
        OpExecutor.Outcome outcome = executor.apply(op);
        client.sendAck(sessionId, seq, outcome.ok() ? "applied" : "rejected", outcome.reason());
    }

    private void applyOp(String sid, OpJournal.JOp op) {
        ObjectNode frame = MAPPER.createObjectNode();
        frame.put("seq", op.seq());
        frame.put("type", op.type());
        frame.set("payload", op.payload());
        OpExecutor.Outcome outcome = executor.apply(frame);
        journal.ack(sid, op.seq(), outcome.ok() ? "applied" : "rejected", outcome.reason());
    }

    /** Paper drain now uses the shared tick budget instead of applying the whole queue at once. */
    private void drainWithBudget(String sid) {
        try {
            registry.get(sid);
        } catch (RuntimeException e) {
            journal.cancelAll(sid);
            return;
        }
        BudgetedDrain.drain(journal, sid, currentMspt(),
            config.opsPerTick(), config.msPerTick(), this::applyOp,
            s -> scheduleOnSessionRegion(s, () -> drainWithBudget(s), 1L));
    }


    private java.util.List<java.util.Map<String, Object>> playersNow() {
        java.util.List<java.util.Map<String, Object>> out = new java.util.ArrayList<>();
        for (org.bukkit.entity.Player p : getServer().getOnlinePlayers()) {
            java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("name", p.getName());
            row.put("dimension", p.getWorld().getName());
            row.put("x", p.getLocation().getX());
            row.put("y", p.getLocation().getY());
            row.put("z", p.getLocation().getZ());
            row.put("health", (double) p.getHealth());
            out.add(row);
        }
        return out;
    }

    private java.util.Map<String, Object> worldNow() {
        var worlds = getServer().getWorlds();
        var w = worlds.isEmpty() ? null : worlds.get(0);
        java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("time", w == null ? 0L : w.getTime());
        row.put("weather", w != null && w.hasStorm() ? "rain" : "clear");
        row.put("dimension", w == null ? "world" : w.getName());
        return row;
    }

    /** Block/entity/item/dimension catalog for search_registry (live server registries). */
    private java.util.List<String> registryIds(String kind) {
        return PaperRegistry.ids(kind);
    }

    private void pumpFrames() {
        int remaining = pump.pump(currentMspt(),
            config.opsPerTick(), config.msPerTick(), this::executeOp);
        if (remaining > 0) {
            if (FOLIA) {
                FoliaSched.runDelayedGlobal(this, this::pumpFrames, 1L);
            } else {
                getServer().getScheduler().runTaskLater(this, this::pumpFrames, 1L);
            }
        }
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
                if (FOLIA) {
                    FoliaSched.runDelayedGlobal(this, this::pumpFrames, 1L);
                } else {
                    getServer().getScheduler().runTaskLater(this, this::pumpFrames, 1L);
                }
                scheduleOnSessionRegion(sid, () -> drainWithBudget(sid), 1L);
            }
            case "cancel" -> {
                pump.cancel(sid);
                if (journal != null) journal.cancelAll(sid);
            }
            default -> { }
        }
    }
}
