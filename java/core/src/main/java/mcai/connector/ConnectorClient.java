package mcai.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Dial-out WebSocket client for one world adapter. Sends register on open,
 * heartbeats every interval, acks ops it applied, and reconnects with capped
 * exponential backoff. The adapter owns apply/snapshot logic via OpsHandler.
 */
public final class ConnectorClient implements AutoCloseable {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public interface OpsHandler {
        /** Apply ops; call {@link #sendAck} for each op once applied/rejected. */
        void onOps(String sessionId, List<JsonNode> ops);
    }

    public interface WatermarkSource {
        Map<String, Long> snapshot();
    }

    public interface HeightmapResponder {
        java.util.List<String> heightmap(int minX, int minZ, int dx, int dz, int maxY);
    }

    public interface ControlHandler {
        /** queue_control relayed by the broker: pause | resume | cancel. */
        void onControl(String sessionId, String action);
    }

    private volatile HeightmapResponder heightmapResponder;

    public void setHeightmapResponder(HeightmapResponder responder) {
        this.heightmapResponder = responder;
    }

    private volatile ControlHandler controlHandler;
    private volatile mcai.core.control.Providers.Players playersResponder;
    private volatile mcai.core.control.Providers.World worldResponder;
    private volatile mcai.core.control.Providers.Registry registryResponder;
    private volatile mcai.core.control.Providers.Deep deepResponder;
    private volatile mcai.core.control.Providers.MapRead mapResponder;
    private volatile mcai.core.control.Providers.Light lightResponder;

    public void setPlayersResponder(mcai.core.control.Providers.Players responder) {
        this.playersResponder = responder;
    }

    public void setWorldResponder(mcai.core.control.Providers.World responder) {
        this.worldResponder = responder;
    }

    public void setRegistryResponder(mcai.core.control.Providers.Registry responder) {
        this.registryResponder = responder;
    }

    /** Wires deep block readback; broker heartbeats then advertise read_deep. */
    public void setDeepResponder(mcai.core.control.Providers.Deep responder) {
        this.deepResponder = responder;
    }

    /** Wires box map reads; broker heartbeats then advertise read_map/read_entities. */
    public void setMapResponder(mcai.core.control.Providers.MapRead responder) {
        this.mapResponder = responder;
    }

    /** Wires light scans; broker heartbeats then advertise read_light. */
    public void setLightResponder(mcai.core.control.Providers.Light responder) {
        this.lightResponder = responder;
    }

    public void setControlHandler(ControlHandler handler) {
        this.controlHandler = handler;
    }

    private volatile boolean entityDecor;
    private volatile boolean blockStates;
    private volatile boolean registrySearch;
    private volatile mcai.core.control.Providers.Actions actionsResponder;
    private volatile boolean actionsEnabled;
    private volatile mcai.core.control.Providers.Nbt nbtResponder;
    private volatile java.util.function.Consumer<String> actionAudit = line -> { };

    /** Adapter capability flags advertised in heartbeats (set once the writer is wired). */
    public void setCapabilities(boolean entityDecor, boolean blockStates, boolean registrySearch) {
        this.entityDecor = entityDecor;
        this.blockStates = blockStates;
        this.registrySearch = registrySearch;
    }

    /** Wires NBT read/write; broker heartbeats then advertise nbt_read/nbt_write. */
    public void setNbtResponder(mcai.core.control.Providers.Nbt responder) {
        this.nbtResponder = responder;
    }

    /** Session lookup for NBT/broker requests that need the extent (embedded mode wires the registry). */
    public interface SessionLookup {
        mcai.core.control.SessionRegistry.Session byId(String sessionId);
    }

    private volatile SessionLookup sessionLookup = id -> {
        throw new IllegalStateException("session lookup not wired");
    };

    public void setSessionLookup(SessionLookup lookup) {
        this.sessionLookup = lookup == null ? id -> {
            throw new IllegalStateException("session lookup not wired");
        } : lookup;
    }

    /** Wires opt-in live actions; heartbeats advertise `actions` only when enabled. */
    public void setActionsResponder(mcai.core.control.Providers.Actions responder, boolean enabled) {
        this.actionsResponder = responder;
        this.actionsEnabled = enabled;
    }

    /** Audit sink; platforms pass their INFO logger. One line per broker action call. */
    public void setActionAudit(java.util.function.Consumer<String> sink) {
        this.actionAudit = sink == null ? line -> { } : sink;
    }

    private final URI url;
    private final String adapterId;
    private final String token;
    private final OpsHandler handler;
    private final WatermarkSource watermarks;
    private final java.util.function.DoubleSupplier mspt;
    private final java.util.function.DoubleSupplier tps;
    private final long heartbeatMs;
    private final long reconnectBaseMs;
    private final long reconnectCapMs;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "mcai-connector");
        t.setDaemon(true);
        return t;
    });
    private final AtomicLong reconnectAttempt = new AtomicLong();
    private volatile WebSocket socket;
    private volatile boolean running;

    public ConnectorClient(URI url, String adapterId, String token, OpsHandler handler,
                           WatermarkSource watermarks,
                           java.util.function.DoubleSupplier mspt, java.util.function.DoubleSupplier tps) {
        this(url, adapterId, token, handler, watermarks, mspt, tps, 5000, 500, 30_000);
    }

    public ConnectorClient(URI url, String adapterId, String token, OpsHandler handler,
                           WatermarkSource watermarks,
                           java.util.function.DoubleSupplier mspt, java.util.function.DoubleSupplier tps,
                           long heartbeatMs, long reconnectBaseMs, long reconnectCapMs) {
        this.url = url;
        this.adapterId = adapterId;
        this.token = token;
        this.handler = handler;
        this.watermarks = watermarks;
        this.mspt = mspt;
        this.tps = tps;
        this.heartbeatMs = heartbeatMs;
        this.reconnectBaseMs = reconnectBaseMs;
        this.reconnectCapMs = reconnectCapMs;
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        connect();
        scheduler.scheduleAtFixedRate(this::sendHeartbeat, heartbeatMs, heartbeatMs, TimeUnit.MILLISECONDS);
    }

    public synchronized void stop() {
        running = false;
        WebSocket ws = socket;
        if (ws != null) {
            // abort(): the close handshake can hang teardown (and mock servers) without a peer ack.
            try {
                ws.abort();
            } catch (RuntimeException ignored) {
                // already closed
            }
            socket = null;
        }
        scheduler.shutdownNow();
    }

    @Override
    public void close() {
        stop();
    }

    public void sendAck(String sessionId, long seq, String state, String reason) {
        ObjectNode msg = MAPPER.createObjectNode();
        msg.put("v", 1);
        msg.put("kind", "ack");
        msg.put("sessionId", sessionId);
        msg.put("seq", seq);
        msg.put("state", state);
        if (reason != null) msg.put("reason", reason);
        send(msg.toString());
    }

    private void connect() {
        if (!running) return;
        HttpClient.newHttpClient()
            .newWebSocketBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .buildAsync(url, new Listener())
            .whenComplete((ws, err) -> {
                if (err != null) scheduleReconnect();
            });
    }

    private void scheduleReconnect() {
        if (!running) return;
        long attempt = reconnectAttempt.getAndIncrement();
        long delay = Math.min(reconnectCapMs, reconnectBaseMs * (1L << Math.min(attempt, 10)));
        scheduler.schedule(this::connect, delay, TimeUnit.MILLISECONDS);
    }

    private void sendHeartbeat() {
        if (!running) return;
        ObjectNode msg = MAPPER.createObjectNode();
        msg.put("v", 1);
        msg.put("kind", "heartbeat");
        ObjectNode wm = msg.putObject("watermarks");
        watermarks.snapshot().forEach(wm::put);
        msg.put("mspt", mspt.getAsDouble());
        msg.put("tps", tps.getAsDouble());
        ObjectNode caps = msg.putObject("capabilities");
        caps.put("topdown_png", true);
        caps.put("native_templates", true);
        caps.put("entity_decor", entityDecor);
        caps.put("block_states", blockStates);
        caps.put("registry_search", registrySearch);
        caps.put("read_deep", deepResponder != null);
        caps.put("read_map", mapResponder != null);
        caps.put("read_entities", mapResponder != null);
        caps.put("read_light", lightResponder != null);
        caps.put("actions", actionsEnabled && actionsResponder != null);
        caps.put("nbt_read", nbtResponder != null);
        caps.put("nbt_write", nbtResponder != null);
        send(msg.toString());
    }

    private void sendRegister() {
        ObjectNode msg = MAPPER.createObjectNode();
        msg.put("v", 1);
        msg.put("kind", "register");
        msg.put("token", token);
        msg.put("adapterId", adapterId);
        send(msg.toString());
    }

    private boolean send(String text) {
        WebSocket ws = socket;
        if (ws == null) return false;
        try {
            ws.sendText(text, true).join();
            return true;
        } catch (RuntimeException e) {
            ws.abort();
            return false;
        }
    }

    private final class Listener implements WebSocket.Listener {
        private final StringBuilder buffer = new StringBuilder();

        @Override
        public void onOpen(WebSocket webSocket) {
            socket = webSocket;
            reconnectAttempt.set(0);
            sendRegister();
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                String text = buffer.toString();
                buffer.setLength(0);
                handle(text);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            socket = null;
            scheduleReconnect();
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            socket = null;
            scheduleReconnect();
        }
    }

    private void handle(String text) {
        try {
            JsonNode msg = MAPPER.readTree(text);
            String kind = msg.path("kind").asText("");
            if ("dispatch".equals(kind)) {
                String sessionId = msg.path("sessionId").asText();
                List<JsonNode> ops = new ArrayList<>();
                msg.path("ops").forEach(ops::add);
                handler.onOps(sessionId, ops);
            } else if ("control".equals(kind)) {
                ControlHandler h = controlHandler;
                if (h != null) h.onControl(msg.path("sessionId").asText(), msg.path("action").asText());
            } else if ("request_heightmap".equals(kind)) {
                String requestId = msg.path("requestId").asText();
                JsonNode b = msg.path("bounds");
                HeightmapResponder responder = heightmapResponder;
                List<String> lines = java.util.List.of();
                if (responder != null && !b.isMissingNode() && !b.isNull()) {
                    int minY = b.path("minY").asInt();
                    int maxY = minY + Math.max(1, b.path("dy").asInt(1)) - 1;
                    lines = responder.heightmap(
                        b.path("minX").asInt(), b.path("minZ").asInt(),
                        Math.max(1, b.path("dx").asInt(1)), Math.max(1, b.path("dz").asInt(1)), maxY);
                }
                ObjectNode reply = MAPPER.createObjectNode();
                reply.put("v", 1);
                reply.put("kind", "heightmap_result");
                reply.put("requestId", requestId);
                var arr = reply.putArray("lines");
                for (String line : lines) arr.add(line);
                send(reply.toString());
            } else if ("request_players".equals(kind)) {
                ObjectNode reply = MAPPER.createObjectNode();
                reply.put("v", 1);
                reply.put("kind", "players_result");
                reply.put("requestId", msg.path("requestId").asText());
                var arr = reply.putArray("players");
                mcai.core.control.Providers.Players responder = playersResponder;
                if (responder != null) for (var row : responder.players()) arr.add(MAPPER.valueToTree(row));
                send(reply.toString());
            } else if ("request_world".equals(kind)) {
                ObjectNode reply = MAPPER.createObjectNode();
                reply.put("v", 1);
                reply.put("kind", "world_result");
                reply.put("requestId", msg.path("requestId").asText());
                mcai.core.control.Providers.World responder = worldResponder;
                reply.set("world", MAPPER.valueToTree(responder != null
                    ? responder.world() : java.util.Map.of("time", 0L, "weather", "clear")));
                send(reply.toString());
            } else if ("request_registry".equals(kind)) {
                String registryKind = brokerRegistryKind(msg.path("registry_kind").asText("block"));
                mcai.core.control.Providers.Registry responder = registryResponder;
                java.util.List<String> all = responder == null ? java.util.List.of() : responder.ids(registryKind);
                mcai.core.control.RegistrySearch.Page page = mcai.core.control.RegistrySearch.search(
                    all, msg.path("query").asText(""), msg.path("limit").asInt(50), msg.path("page").asInt(0));
                ObjectNode reply = MAPPER.createObjectNode();
                reply.put("v", 1);
                reply.put("kind", "registry_result");
                reply.put("requestId", msg.path("requestId").asText());
                var arr = reply.putArray("ids");
                for (String id : page.ids()) arr.add(id);
                reply.put("total", page.total());
                reply.put("has_more", page.hasMore());
                send(reply.toString());
            } else if ("request_scan_region".equals(kind)) {
                ObjectNode reply = MAPPER.createObjectNode();
                reply.put("v", 1);
                reply.put("kind", "scan_region_result");
                reply.put("requestId", msg.path("requestId").asText());
                mcai.core.control.Providers.Deep responder = deepResponder;
                JsonNode b = msg.path("box");
                if (responder == null) {
                    reply.put("error", "unsupported");
                } else {
                    reply.set("result", responder.scan(
                        b.path("min").get(0).asInt(), b.path("min").get(1).asInt(), b.path("min").get(2).asInt(),
                        b.path("max").get(0).asInt(), b.path("max").get(1).asInt(), b.path("max").get(2).asInt(),
                        msg.path("palette").asBoolean(true), msg.path("height").asBoolean(true)));
                }
                send(reply.toString());
            } else if ("request_get_block".equals(kind)) {
                ObjectNode reply = MAPPER.createObjectNode();
                reply.put("v", 1);
                reply.put("kind", "get_block_result");
                reply.put("requestId", msg.path("requestId").asText());
                mcai.core.control.Providers.Deep responder = deepResponder;
                JsonNode pos = msg.path("pos");
                if (responder == null) {
                    reply.put("error", "unsupported");
                } else {
                    ObjectNode block = responder.block(pos.get(0).asInt(), pos.get(1).asInt(), pos.get(2).asInt());
                    if (block == null) reply.putNull("block");
                    else reply.set("block", block);
                }
                send(reply.toString());
            } else if ("request_verify_plan".equals(kind)) {
                ObjectNode reply = MAPPER.createObjectNode();
                reply.put("v", 1);
                reply.put("kind", "verify_plan_result");
                reply.put("requestId", msg.path("requestId").asText());
                mcai.core.control.Providers.Deep responder = deepResponder;
                if (responder == null) {
                    reply.put("error", "unsupported");
                } else {
                    JsonNode result = responder.verify(msg.path("cells"));
                    reply.put("pass", result.path("pass").asBoolean());
                    reply.put("checked", result.path("checked").asInt());
                    reply.set("mismatches", result.path("mismatches"));
                    reply.put("truncated", result.path("truncated").asBoolean());
                    reply.put("mismatched_total", result.path("mismatched_total").asInt());
                }
                send(reply.toString());
            } else if ("request_find_blocks".equals(kind)) {
                ObjectNode reply = MAPPER.createObjectNode();
                reply.put("v", 1);
                reply.put("kind", "find_blocks_result");
                reply.put("requestId", msg.path("requestId").asText());
                mcai.core.control.Providers.MapRead responder = mapResponder;
                JsonNode b = msg.path("box");
                if (responder == null) {
                    reply.put("error", "unsupported");
                } else {
                    java.util.List<String> ids = new ArrayList<>();
                    msg.path("blocks").forEach(node -> ids.add(node.asText()));
                    ObjectNode result = responder.findBlocks(
                        b.path("min").get(0).asInt(), b.path("min").get(1).asInt(), b.path("min").get(2).asInt(),
                        b.path("max").get(0).asInt(), b.path("max").get(1).asInt(), b.path("max").get(2).asInt(),
                        ids);
                    reply.set("positions", result.path("positions"));
                    reply.put("total", result.path("total").asInt());
                    reply.put("truncated", result.path("truncated").asBoolean());
                }
                send(reply.toString());
            } else if ("request_get_entities".equals(kind)) {
                ObjectNode reply = MAPPER.createObjectNode();
                reply.put("v", 1);
                reply.put("kind", "get_entities_result");
                reply.put("requestId", msg.path("requestId").asText());
                mcai.core.control.Providers.MapRead responder = mapResponder;
                JsonNode b = msg.path("box");
                if (responder == null) {
                    reply.put("error", "unsupported");
                } else {
                    ObjectNode result = responder.entities(
                        b.path("min").get(0).asInt(), b.path("min").get(1).asInt(), b.path("min").get(2).asInt(),
                        b.path("max").get(0).asInt(), b.path("max").get(1).asInt(), b.path("max").get(2).asInt());
                    reply.set("entities", result.path("entities"));
                    reply.put("total", result.path("total").asInt());
                    reply.put("truncated", result.path("truncated").asBoolean());
                }
                send(reply.toString());
            } else if ("request_get_biome".equals(kind)) {
                ObjectNode reply = MAPPER.createObjectNode();
                reply.put("v", 1);
                reply.put("kind", "get_biome_result");
                reply.put("requestId", msg.path("requestId").asText());
                mcai.core.control.Providers.MapRead responder = mapResponder;
                JsonNode b = msg.path("box");
                if (responder == null) {
                    reply.put("error", "unsupported");
                } else {
                    ObjectNode result = responder.biome(
                        b.path("min").get(0).asInt(), b.path("min").get(1).asInt(), b.path("min").get(2).asInt(),
                        b.path("max").get(0).asInt(), b.path("max").get(1).asInt(), b.path("max").get(2).asInt());
                    reply.set("biome", result.path("biome"));
                    reply.set("counts", result.path("counts"));
                    reply.put("sampled", result.path("sampled").asInt());
                }
                send(reply.toString());
            } else if ("request_scan_light".equals(kind)) {
                ObjectNode reply = MAPPER.createObjectNode();
                reply.put("v", 1);
                reply.put("kind", "scan_light_result");
                reply.put("requestId", msg.path("requestId").asText());
                mcai.core.control.Providers.Light responder = lightResponder;
                JsonNode b = msg.path("box");
                if (responder == null) {
                    reply.put("error", "adapter does not support scan_light (read_light=false)");
                    reply.put("code", "light_unsupported");
                } else {
                    try {
                        reply.set("result", responder.scan(
                            b.path("min").get(0).asInt(), b.path("min").get(1).asInt(), b.path("min").get(2).asInt(),
                            b.path("max").get(0).asInt(), b.path("max").get(1).asInt(), b.path("max").get(2).asInt(),
                            msg.path("threshold").asInt(8)));
                    } catch (RuntimeException e) {
                        reply.put("error", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                        reply.put("code", "light_failed");
                    }
                }
                send(reply.toString());
            } else if ("request_get_nbt".equals(kind)) {
                ObjectNode reply = MAPPER.createObjectNode();
                reply.put("v", 1);
                reply.put("kind", "get_nbt_result");
                reply.put("requestId", msg.path("requestId").asText());
                mcai.core.control.Providers.Nbt responder = nbtResponder;
                if (responder == null) {
                    reply.put("error", "unsupported");
                    reply.put("code", "nbt_unsupported");
                } else {
                    try {
                        mcai.core.control.NbtOps.Target t = nbtTarget(msg);
                        mcai.core.control.SessionRegistry.Session s = sessionView(msg.path("session_id").asText());
                        ObjectNode result = responder.read(t, msg.path("path").asText(""), s);
                        reply.set("result", result);
                    } catch (mcai.core.control.NbtOps.NbtError e) {
                        reply.put("error", e.getMessage());
                        reply.put("code", e.code());
                    } catch (RuntimeException e) {
                        reply.put("error", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                        reply.put("code", "nbt_failed");
                    }
                }
                send(reply.toString());
            } else if ("request_set_nbt".equals(kind)) {
                ObjectNode reply = MAPPER.createObjectNode();
                reply.put("v", 1);
                reply.put("kind", "set_nbt_result");
                reply.put("requestId", msg.path("requestId").asText());
                mcai.core.control.Providers.Nbt responder = nbtResponder;
                if (responder == null) {
                    reply.put("error", "unsupported");
                    reply.put("code", "nbt_unsupported");
                } else {
                    try {
                        mcai.core.control.NbtOps.Target t = nbtTarget(msg);
                        String snbt = msg.path("nbt").asText("");
                        mcai.core.control.NbtOps.validate(snbt);
                        mcai.core.control.SessionRegistry.Session s = sessionView(msg.path("session_id").asText());
                        ObjectNode result = responder.write(t, snbt, msg.path("merge").asBoolean(true), s);
                        reply.set("result", result);
                    } catch (mcai.core.control.NbtOps.NbtError e) {
                        reply.put("error", e.getMessage());
                        reply.put("code", e.code());
                    } catch (RuntimeException e) {
                        reply.put("error", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                        reply.put("code", "nbt_failed");
                    }
                }
                send(reply.toString());
            } else if ("request_action".equals(kind)) {
                handleAction(msg);
            }
        } catch (Exception ignored) {
            // malformed frame: drop; heartbeat will surface liveness.
        }
    }

    /** Broker frame target -> validated NbtOps.Target. */
    private static mcai.core.control.NbtOps.Target nbtTarget(JsonNode msg) {
        return mcai.core.control.NbtOps.target(msg);
    }

    /** Broker registry_kind -> catalog kind; unknown values fall back to block. */
    private static String brokerRegistryKind(String raw) {
        return switch (raw) {
            case "entity", "item", "dimension" -> raw;
            default -> "block";
        };
    }

    /** Broker frame session_id -> live session (adapter-side extent contract). */
    private mcai.core.control.SessionRegistry.Session sessionView(String sessionId) {
        mcai.core.control.SessionRegistry.Session s = sessionLookup.byId(sessionId);
        if (s == null || !"active".equals(s.state())) {
            throw new mcai.core.control.NbtOps.NbtError("session_inactive", "session is not active");
        }
        return s;
    }

    /** Broker action request: re-gate by config, re-validate typed args, execute, audit. */
    private void handleAction(JsonNode msg) {        long startNanos = System.nanoTime();
        JsonNode request = msg.path("action");
        String tool = request.path("tool").asText("");
        JsonNode args = request.path("args");
        ObjectNode reply = MAPPER.createObjectNode();
        reply.put("v", 1);
        reply.put("kind", "action_result");
        reply.put("requestId", msg.path("requestId").asText());
        String result = "error(actions_disabled)";
        mcai.core.control.Providers.Actions responder = actionsResponder;
        if (!actionsEnabled || responder == null) {
            reply.put("ok", false);
            reply.put("code", "actions_disabled");
            reply.put("error", "opt-in actions are off; set enable-actions=true (or MC_AI_ENABLE_ACTIONS) in the adapter config and restart");
        } else {
            String err = mcai.core.control.Actions.validate(tool, args);
            if (err != null) {
                reply.put("ok", false);
                reply.put("code", "schema");
                reply.put("error", err);
                result = "error(schema)";
            } else {
                try {
                    reply.put("ok", true);
                    reply.set("result", mcai.core.control.Actions.run(responder, tool, args));
                    result = "ok";
                } catch (mcai.core.control.ActionError e) {
                    reply.put("ok", false);
                    reply.put("code", e.getCode());
                    reply.put("error", e.getMessage());
                    result = "error(" + e.getCode() + ")";
                } catch (UnsupportedOperationException e) {
                    reply.put("ok", false);
                    reply.put("code", "adapter_unsupported");
                    reply.put("error", "action not supported on this adapter");
                    result = "error(adapter_unsupported)";
                } catch (RuntimeException e) {
                    reply.put("ok", false);
                    reply.put("code", "action_failed");
                    reply.put("error", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                    result = "error(action_failed)";
                }
            }
        }
        long ms = (System.nanoTime() - startNanos) / 1_000_000;
        try {
            actionAudit.accept("action audit: who=broker tool=" + tool + " args="
                + mcai.core.control.Actions.summarize(tool, args) + " result=" + result + " dur=" + ms + "ms");
        } catch (RuntimeException ignored) {
            // logging must never break dispatch
        }
        send(reply.toString());
    }
}
