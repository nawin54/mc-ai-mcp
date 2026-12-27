package mcai.connector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import mcai.core.control.DeepRead;
import mcai.core.control.Providers;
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
    void registryItemAndDimensionKindsReachTheResponder() throws Exception {
        BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        server = new MockWebServer();
        server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                webSocket.send("{\"v\":1,\"kind\":\"request_registry\",\"requestId\":\"i1\","
                    + "\"registry_kind\":\"item\",\"query\":\"sword\",\"limit\":5,\"page\":0}");
                webSocket.send("{\"v\":1,\"kind\":\"request_registry\",\"requestId\":\"d1\","
                    + "\"registry_kind\":\"dimension\",\"query\":\"\",\"limit\":10,\"page\":0}");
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
        client.setRegistryResponder(kind -> switch (kind) {
            case "item" -> List.of("minecraft:diamond_sword", "minecraft:stone_sword");
            case "dimension" -> List.of("minecraft:overworld", "minecraft:the_end");
            default -> List.of();
        });
        client.start();

        boolean sawItem = false;
        boolean sawDimension = false;
        long deadline = System.currentTimeMillis() + 5_000;
        while ((!sawItem || !sawDimension) && System.currentTimeMillis() < deadline) {
            String frame = frames.poll(500, TimeUnit.MILLISECONDS);
            if (frame == null || !frame.contains("\"kind\":\"registry_result\"")) continue;
            if (frame.contains("\"requestId\":\"i1\"") && frame.contains("\"minecraft:diamond_sword\"")) sawItem = true;
            if (frame.contains("\"requestId\":\"d1\"") && frame.contains("\"minecraft:the_end\"")) sawDimension = true;
        }
        assertTrue(sawItem, "item kind must reach the responder");
        assertTrue(sawDimension, "dimension kind must reach the responder");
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

    @Test
    void deepRequestsAreAnsweredFromTheResponder() throws Exception {
        BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        server = new MockWebServer();
        server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                webSocket.send("{\"v\":1,\"kind\":\"request_scan_region\",\"sessionId\":\"s1\",\"requestId\":\"r1\","
                    + "\"box\":{\"min\":[0,0,0],\"max\":[1,0,1]},\"palette\":true,\"height\":true}");
                webSocket.send("{\"v\":1,\"kind\":\"request_get_block\",\"sessionId\":\"s1\",\"requestId\":\"r2\",\"pos\":[0,0,0]}");
                webSocket.send("{\"v\":1,\"kind\":\"request_verify_plan\",\"sessionId\":\"s1\",\"requestId\":\"r3\","
                    + "\"cells\":[{\"pos\":[0,0,0],\"block\":\"minecraft:stone\"}]}");
            }

            @Override
            public void onMessage(WebSocket webSocket, String text) {
                frames.add(text);
            }
        }));
        server.start();

        Map<String, String> world = new HashMap<>();
        world.put("0,0,0", "minecraft:stone");
        world.put("1,0,1", "minecraft:oak_stairs[facing=east]");
        DeepRead.Source src = (x, y, z) -> world.get(x + "," + y + "," + z);
        client = new ConnectorClient(wsUri(server), "paper-1", "tok-1",
            (sid, ops) -> { }, () -> Map.of(), () -> 0.0, () -> 20.0, 60_000, 100, 1_000);
        client.setDeepResponder(new Providers.Deep() {
            @Override
            public ObjectNode scan(int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                   boolean palette, boolean height) {
                return DeepRead.scan(src, minX, minY, minZ, maxX, maxY, maxZ, palette, height);
            }

            @Override
            public ObjectNode block(int x, int y, int z) {
                return DeepRead.blockJson(src, x, y, z);
            }

            @Override
            public ObjectNode verify(JsonNode cells) {
                return DeepRead.verify(src, cells);
            }
        });
        client.start();

        ObjectMapper mapper = new ObjectMapper();
        Map<String, JsonNode> replies = new HashMap<>();
        long deadline = System.currentTimeMillis() + 5_000;
        while (replies.size() < 3 && System.currentTimeMillis() < deadline) {
            String frame = frames.poll(500, TimeUnit.MILLISECONDS);
            if (frame == null) continue;
            JsonNode node = mapper.readTree(frame);
            String requestId = node.path("requestId").asText("");
            if (!requestId.isEmpty()) replies.put(requestId, node);
        }
        assertEquals(3, replies.size(), "expected three deep replies");
        assertEquals("scan_region_result", replies.get("r1").path("kind").asText());
        boolean sawStone = false;
        for (JsonNode entry : replies.get("r1").path("result").path("palette")) {
            if ("minecraft:stone".equals(entry.path("id").asText())) sawStone = true;
        }
        assertTrue(sawStone, "palette carries the stone block");
        assertEquals(4, replies.get("r1").path("result").path("cells").asInt());
        assertEquals("minecraft:stone", replies.get("r2").path("block").path("id").asText());
        assertTrue(replies.get("r3").path("pass").asBoolean());
        assertEquals(1, replies.get("r3").path("checked").asInt());
    }

    @Test
    void mapRequestsAreAnsweredFromTheMapResponder() throws Exception {
        BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        server = new MockWebServer();
        server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                webSocket.send("{\"v\":1,\"kind\":\"request_find_blocks\",\"sessionId\":\"s1\",\"requestId\":\"m1\","
                    + "\"box\":{\"min\":[0,0,0],\"max\":[1,0,1]},\"blocks\":[\"minecraft:stone\"]}");
                webSocket.send("{\"v\":1,\"kind\":\"request_get_entities\",\"sessionId\":\"s1\",\"requestId\":\"m2\","
                    + "\"box\":{\"min\":[0,0,0],\"max\":[3,3,3]}}");
                webSocket.send("{\"v\":1,\"kind\":\"request_get_biome\",\"sessionId\":\"s1\",\"requestId\":\"m3\","
                    + "\"box\":{\"min\":[0,0,0],\"max\":[1,0,1]}}");
            }

            @Override
            public void onMessage(WebSocket webSocket, String text) {
                frames.add(text);
            }
        }));
        server.start();

        Map<String, String> world = new HashMap<>();
        world.put("0,0,0", "minecraft:stone");
        world.put("1,0,1", "minecraft:oak_stairs[facing=east]");
        DeepRead.Source src = (x, y, z) -> world.get(x + "," + y + "," + z);
        client = new ConnectorClient(wsUri(server), "paper-1", "tok-1",
            (sid, ops) -> { }, () -> Map.of(), () -> 0.0, () -> 20.0, 60_000, 100, 1_000);
        client.setMapResponder(new Providers.MapRead() {
            @Override
            public ObjectNode findBlocks(int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                         List<String> ids) {
                return DeepRead.find(src, minX, minY, minZ, maxX, maxY, maxZ, ids);
            }

            @Override
            public ObjectNode entities(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
                return DeepRead.entitiesReply(List.of(
                    new DeepRead.EntityRow("minecraft:cow", "u-1", minX, minY, minZ)), 1);
            }

            @Override
            public ObjectNode biome(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
                return DeepRead.biomeReply(Map.of("minecraft:plains", 4));
            }
        });
        client.start();

        ObjectMapper mapper = new ObjectMapper();
        Map<String, JsonNode> replies = new HashMap<>();
        long deadline = System.currentTimeMillis() + 5_000;
        while (replies.size() < 3 && System.currentTimeMillis() < deadline) {
            String frame = frames.poll(500, TimeUnit.MILLISECONDS);
            if (frame == null) continue;
            JsonNode node = mapper.readTree(frame);
            String requestId = node.path("requestId").asText("");
            if (!requestId.isEmpty()) replies.put(requestId, node);
        }
        assertEquals(3, replies.size(), "expected three map replies");
        assertEquals("find_blocks_result", replies.get("m1").path("kind").asText());
        assertEquals(1, replies.get("m1").path("total").asInt());
        assertEquals("minecraft:stone", replies.get("m1").path("positions").get(0).path("id").asText());
        assertEquals("get_entities_result", replies.get("m2").path("kind").asText());
        assertEquals("minecraft:cow", replies.get("m2").path("entities").get(0).path("type").asText());
        assertEquals("u-1", replies.get("m2").path("entities").get(0).path("uuid").asText());
        assertEquals("get_biome_result", replies.get("m3").path("kind").asText());
        assertEquals("minecraft:plains", replies.get("m3").path("biome").asText());
        assertEquals(4, replies.get("m3").path("sampled").asInt());
    }

    @Test
    void lightRequestIsAnsweredFromTheLightResponder() throws Exception {
        BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        server = new MockWebServer();
        server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                webSocket.send("{\"v\":1,\"kind\":\"request_scan_light\",\"sessionId\":\"s1\",\"requestId\":\"l1\","
                    + "\"box\":{\"min\":[0,0,0],\"max\":[1,0,0]},\"threshold\":8}");
            }

            @Override
            public void onMessage(WebSocket webSocket, String text) {
                frames.add(text);
            }
        }));
        server.start();
        client = new ConnectorClient(wsUri(server), "paper-1", "tok-1",
            (sid, ops) -> { }, () -> Map.of(), () -> 0.0, () -> 20.0, 60_000, 100, 1_000);
        client.setLightResponder((minX, minY, minZ, maxX, maxY, maxZ, threshold) ->
            DeepRead.light((x, y, z) -> new DeepRead.LightSample(x == 0 ? 2 : 12, 1, 0),
                minX, minY, minZ, maxX, maxY, maxZ, threshold));
        client.start();

        ObjectMapper mapper = new ObjectMapper();
        JsonNode reply = null;
        long deadline = System.currentTimeMillis() + 5_000;
        while (reply == null && System.currentTimeMillis() < deadline) {
            String frame = frames.poll(500, TimeUnit.MILLISECONDS);
            if (frame == null) continue;
            JsonNode node = mapper.readTree(frame);
            if ("scan_light_result".equals(node.path("kind").asText())) reply = node;
        }
        assertTrue(reply != null, "expected scan_light reply");
        assertEquals("l1", reply.path("requestId").asText());
        assertEquals(2, reply.path("result").path("cells").asInt());
        assertEquals(1, reply.path("result").path("dark_total").asInt());
        assertEquals(7.0, reply.path("result").path("effective").path("avg").asDouble());
    }

    @Test
    void actionRequestsAreGatedEnabledAndAudited() throws Exception {
        BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        BlockingQueue<WebSocket> socketRef = new LinkedBlockingQueue<>();
        server = new MockWebServer();
        server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                socketRef.add(webSocket);
            }

            @Override
            public void onMessage(WebSocket webSocket, String text) {
                frames.add(text);
            }
        }));
        server.start();

        List<String> teleported = new ArrayList<>();
        List<String> audit = new ArrayList<>();
        Providers.Actions fake = new Providers.Actions() {
            @Override
            public void teleport(String player, double x, double y, double z) {
                teleported.add(player + "@" + x + "," + y + "," + z);
            }

            @Override
            public int give(String player, String item, int count) {
                return count;
            }

            @Override
            public void message(String player, String message) {
            }

            @Override
            public void time(long ticks) {
            }

            @Override
            public void weather(String weather, Integer durationSeconds) {
            }

            @Override
            public void sound(String sound, String player, double[] pos) {
            }
        };
        client = new ConnectorClient(wsUri(server), "paper-1", "tok-1",
            (sid, ops) -> { }, () -> Map.of(), () -> 0.0, () -> 20.0,
            100, 100, 1_000);
        client.setActionsResponder(fake, false);
        client.setActionAudit(audit::add);
        client.start();

        WebSocket serverWs = socketRef.poll(5, TimeUnit.SECONDS);
        assertTrue(serverWs != null, "expected an open server websocket");
        serverWs.send("{\"v\":1,\"kind\":\"request_action\",\"requestId\":\"a1\",\"action\":"
            + "{\"tool\":\"teleport_player\",\"args\":{\"player\":\"Steve\",\"pos\":[1,64,2]}}}");

        String off = pollFor(frames, "\"kind\":\"action_result\"");
        assertTrue(off.contains("\"ok\":false"), "expected gated reply, got " + off);
        assertTrue(off.contains("actions_disabled"));
        assertEquals(0, teleported.size());
        assertEquals(1, audit.size());
        assertTrue(audit.get(0).contains("tool=teleport_player"));
        assertTrue(audit.get(0).contains("result=error(actions_disabled)"));

        client.setActionsResponder(fake, true);
        serverWs.send("{\"v\":1,\"kind\":\"request_action\",\"requestId\":\"a2\",\"action\":"
            + "{\"tool\":\"teleport_player\",\"args\":{\"player\":\"Steve\",\"pos\":[1,64,2]}}}");

        String on = pollFor(frames, "\"requestId\":\"a2\"");
        assertTrue(on.contains("\"ok\":true"), "expected enabled reply, got " + on);
        assertEquals(List.of("Steve@1.0,64.0,2.0"), teleported);
        assertEquals(2, audit.size());
        assertTrue(audit.get(1).contains("result=ok"));

        String heartbeat = pollFor(frames, "\"actions\":true");
        assertTrue(heartbeat.contains("\"kind\":\"heartbeat\""), "expected actions capability, got " + heartbeat);
    }

    private static String pollFor(BlockingQueue<String> frames, String needle) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline) {
            String frame = frames.poll(500, TimeUnit.MILLISECONDS);
            if (frame != null && frame.contains(needle)) return frame;
        }
        throw new AssertionError("timed out waiting for frame containing " + needle);
    }
}
