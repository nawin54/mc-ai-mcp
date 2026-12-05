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
        caps.put("topdown_png", false);
        caps.put("native_templates", false);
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
            }
            // control / request_heightmap: v1 adapter ignores; server tolerates silence.
        } catch (Exception ignored) {
            // malformed frame: drop; heartbeat will surface liveness.
        }
    }
}
