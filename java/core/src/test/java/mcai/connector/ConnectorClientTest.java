package mcai.connector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ConnectorClientTest {
    private MockWebServer server;
    private ConnectorClient client;

    @AfterEach
    void tearDown() throws Exception {
        if (client != null) client.stop();
        if (server != null) server.shutdown();
    }

    private static URI wsUri(MockWebServer server) {
        return URI.create("ws" + server.url("/adapter").toString().substring(4));
    }

    @Test
    void registersWithTokenAndAdapterIdOnConnect() throws Exception {
        BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        server = new MockWebServer();
        server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
            @Override
            public void onMessage(WebSocket webSocket, String text) {
                frames.add(text);
            }
        }));
        server.start();

        client = new ConnectorClient(wsUri(server), "paper-1", "tok-1",
            (sid, ops) -> { }, () -> Map.of(), () -> 0.0, () -> 20.0,
            60_000, 100, 1_000);
        client.start();

        String register = frames.poll(5, TimeUnit.SECONDS);
        assertTrue(register != null && register.contains("\"kind\":\"register\""), "expected register frame, got " + register);
        assertTrue(register.contains("\"adapterId\":\"paper-1\""));
        assertTrue(register.contains("\"token\":\"tok-1\""));
    }

    @Test
    void dispatchInvokesHandlerAndAckIsSent() throws Exception {
        BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        BlockingQueue<String> dispatched = new LinkedBlockingQueue<>();
        server = new MockWebServer();
        server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                webSocket.send("{\"v\":1,\"kind\":\"dispatch\",\"sessionId\":\"s1\",\"ops\":[{\"seq\":1,\"type\":\"fill_box\"}]}");
            }

            @Override
            public void onMessage(WebSocket webSocket, String text) {
                frames.add(text);
            }
        }));
        server.start();

        client = new ConnectorClient(wsUri(server), "paper-1", "tok-1",
            (sid, ops) -> {
                dispatched.add(sid + ":" + ops.size());
                client.sendAck(sid, ops.get(0).get("seq").asLong(), "applied", null);
            }, () -> Map.of("s1", 0L), () -> 0.0, () -> 20.0,
            60_000, 100, 1_000);
        client.start();

        assertEquals("s1:1", dispatched.poll(5, TimeUnit.SECONDS));
        boolean sawAck = false;
        long deadline = System.currentTimeMillis() + 5_000;
        while (!sawAck && System.currentTimeMillis() < deadline) {
            String frame = frames.poll(500, TimeUnit.MILLISECONDS);
            if (frame != null && frame.contains("\"kind\":\"ack\"") && frame.contains("\"seq\":1")) sawAck = true;
        }
        assertTrue(sawAck, "expected ack frame");
    }

    @Test
    void controlFramesReachTheControlHandler() throws Exception {
        BlockingQueue<String> controls = new LinkedBlockingQueue<>();
        server = new MockWebServer();
        server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                webSocket.send("{\"v\":1,\"kind\":\"control\",\"sessionId\":\"s1\",\"action\":\"pause\"}");
                webSocket.send("{\"v\":1,\"kind\":\"control\",\"sessionId\":\"s1\",\"action\":\"resume\"}");
            }
        }));
        server.start();

        client = new ConnectorClient(wsUri(server), "paper-1", "tok-1",
            (sid, ops) -> { }, () -> Map.of(), () -> 0.0, () -> 20.0,
            60_000, 100, 1_000);
        client.setControlHandler((sid, action) -> controls.add(sid + ":" + action));
        client.start();

        assertEquals("s1:pause", controls.poll(5, TimeUnit.SECONDS));
        assertEquals("s1:resume", controls.poll(5, TimeUnit.SECONDS));
    }

    @Test
    void reconnectsAfterServerClose() throws Exception {
        java.util.concurrent.atomic.AtomicInteger opens = new java.util.concurrent.atomic.AtomicInteger();
        server = new MockWebServer();
        WebSocketListener listener = new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                opens.incrementAndGet();
                webSocket.close(1000, "bye");
            }
        };
        server.enqueue(new MockResponse().withWebSocketUpgrade(listener));
        server.enqueue(new MockResponse().withWebSocketUpgrade(listener));
        server.start();

        client = new ConnectorClient(wsUri(server), "paper-1", "tok-1",
            (sid, ops) -> { }, () -> Map.of(), () -> 0.0, () -> 20.0,
            60_000, 100, 1_000);
        client.start();

        long deadline = System.currentTimeMillis() + 8_000;
        while (opens.get() < 2 && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertEquals(2, opens.get(), "client should reconnect after close");
    }

    @Test
    void registryRequestsAreAnsweredFromTheResponder() throws Exception {
        BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        server = new MockWebServer();
        server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                webSocket.send("{\"v\":1,\"kind\":\"request_registry\",\"requestId\":\"r1\","
                    + "\"registry_kind\":\"entity\",\"query\":\"cow\",\"limit\":5,\"page\":0}");
            }

            @Override
            public void onMessage(WebSocket webSocket, String text) {
                frames.add(text);
            }
        }));
        server.start();

        client = new ConnectorClient(wsUri(server), "paper-1", "tok-1",
            (sid, ops) -> { }, () -> Map.of(), () -> 0.0, () -> 20.0,
            60_000, 100, 1_000);
        client.setRegistryResponder(kind -> "entity".equals(kind)
            ? List.of("minecraft:cow", "minecraft:armor_stand") : List.of("minecraft:stone"));
        client.setCapabilities(true, true, true);
        client.start();

        boolean sawReply = false;
        long deadline = System.currentTimeMillis() + 5_000;
        while (!sawReply && System.currentTimeMillis() < deadline) {
            String frame = frames.poll(500, TimeUnit.MILLISECONDS);
            if (frame != null && frame.contains("\"kind\":\"registry_result\"")) {
                assertTrue(frame.contains("\"requestId\":\"r1\""));
                assertTrue(frame.contains("\"minecraft:cow\""));
                assertTrue(frame.contains("\"total\":1"));
                sawReply = true;
            }
        }
        assertTrue(sawReply, "expected registry_result frame");
    }

    @Test
    void heartbeatCarriesWatermarks() throws Exception {
        BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        server = new MockWebServer();
        server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
            @Override
            public void onMessage(WebSocket webSocket, String text) {
                frames.add(text);
            }
        }));
        server.start();

        client = new ConnectorClient(wsUri(server), "paper-1", "tok-1",
            (sid, ops) -> { }, () -> Map.of("s1", 42L), () -> 3.5, () -> 19.8,
            100, 100, 1_000);
        client.start();

        boolean sawHeartbeat = false;
        long deadline = System.currentTimeMillis() + 5_000;
        while (!sawHeartbeat && System.currentTimeMillis() < deadline) {
            String frame = frames.poll(500, TimeUnit.MILLISECONDS);
            if (frame != null && frame.contains("\"kind\":\"heartbeat\"")) {
                assertTrue(frame.contains("\"s1\":42"));
                sawHeartbeat = true;
            }
        }
        assertTrue(sawHeartbeat, "expected heartbeat frame");
    }
}
