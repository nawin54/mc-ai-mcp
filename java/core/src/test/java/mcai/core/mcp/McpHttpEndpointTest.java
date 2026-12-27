package mcai.core.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Set;
import mcai.core.control.OpJournal;
import mcai.core.control.SessionRegistry;
import mcai.core.control.ToolRouter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class McpHttpEndpointTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TOKEN = "test-token";

    private McpHttpEndpoint endpoint;
    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void setUp() throws Exception {
        SessionRegistry sessions = new SessionRegistry(256, 128, 256, 60_000);
        OpJournal journal = new OpJournal();
        ToolRouter router = new ToolRouter(sessions, journal,
            (sid, op, s) -> journal.ack(sid, op.seq(), "applied", null), sid -> { },
            s -> List.of("zz", "zz"), () -> 0L, 512, 100_000);
        // v0.15.0 flipped the release default to askeverytime; endpoint fixtures stay on fullaccess.
        router.setAccessMode(mcai.core.AccessMode.FULL_ACCESS);
        router.setRegistryProvider(kind -> switch (kind) {
            case "entity" -> List.of("minecraft:armor_stand", "minecraft:cow");
            case "item" -> List.of("minecraft:stone_sword", "minecraft:stick");
            case "dimension" -> List.of("minecraft:overworld", "minecraft:the_end", "minecraft:the_nether");
            default -> List.of("minecraft:oak_stairs", "minecraft:stone", "minecraft:stone_bricks");
        });
        endpoint = new McpHttpEndpoint("127.0.0.1", 0, Set.of(TOKEN), router, "0.2.0-test");
        endpoint.start();
    }

    @AfterEach
    void tearDown() {
        endpoint.close();
    }

    private HttpResponse<String> post(String body, boolean auth) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + endpoint.port() + "/mcp"))
            .header("content-type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body));
        if (auth) b.header("Authorization", "Bearer " + TOKEN);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void rejectsMissingBearer() throws Exception {
        HttpResponse<String> r = post("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}", false);
        assertEquals(401, r.statusCode());
    }

    @Test
    void initializeAndToolsList() throws Exception {
        HttpResponse<String> init = post("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}", true);
        JsonNode initBody = MAPPER.readTree(init.body());
        assertEquals("2025-06-18", initBody.path("result").path("protocolVersion").asText());

        HttpResponse<String> list = post("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}", true);
        JsonNode tools = MAPPER.readTree(list.body()).path("result").path("tools");
        assertEquals(51, tools.size());
        boolean hasScanLight = false;
        boolean hasBulk = false;
        boolean hasApplyOps = false;
        boolean hasSugar = false;
        boolean hasSlab = false;
        boolean hasBuildGuide = false;
        boolean hasOptInAction = false;
        boolean hasPlanAdvisory = false;
        boolean hasSubmitPlan = false;
        boolean hasPlanStatus = false;
        boolean hasGetNbt = false;
        boolean hasSetNbt = false;
        JsonNode planSchema = null;
        for (JsonNode t : tools) {
            if ("get_nbt".equals(t.path("name").asText())) hasGetNbt = true;
            if ("scan_light".equals(t.path("name").asText()) && t.has("inputSchema")) hasScanLight = true;
            if ("set_nbt".equals(t.path("name").asText())) hasSetNbt = true;
            if ("fill_box".equals(t.path("name").asText()) && t.path("description").asText().contains("PRIMARY BULK")) {
                hasBulk = true;
            }
            if ("apply_ops".equals(t.path("name").asText())) hasApplyOps = true;
            if ("wall_run".equals(t.path("name").asText())) hasSugar = true;
            if ("floor_slab".equals(t.path("name").asText())) hasSlab = true;
            if ("build_guide".equals(t.path("name").asText())) hasBuildGuide = true;
            if ("teleport_player".equals(t.path("name").asText())
                && t.path("description").asText().contains("on by default since v0.15.0")
                && t.path("description").asText().contains("enable-actions=false")) {
                hasOptInAction = true;
            }
            if ("plan_layout".equals(t.path("name").asText())
                && t.path("description").asText().contains("advisory")
                && t.path("description").asText().contains("confirm")) {
                hasPlanAdvisory = true;
                planSchema = t.path("inputSchema");
            }
            if ("submit_plan".equals(t.path("name").asText()) && t.path("description").asText().contains("PLAN APPROVAL")) {
                hasSubmitPlan = true;
            }
            if ("plan_status".equals(t.path("name").asText()) && t.path("description").asText().contains("Read-only plan status")) {
                hasPlanStatus = true;
            }
        }
        assertTrue(hasBulk);
        assertTrue(hasScanLight, "scan_light must be advertised");
        assertTrue(hasApplyOps);
        assertTrue(hasSugar);
        assertTrue(hasSlab);
        assertTrue(hasBuildGuide);
        assertTrue(hasOptInAction);
        assertTrue(hasSubmitPlan, "submit_plan must be advertised");
        assertTrue(hasPlanStatus, "plan_status must be advertised");
        assertTrue(hasGetNbt, "get_nbt must be advertised");
        assertTrue(hasSetNbt, "set_nbt must be advertised");
        assertTrue(hasPlanAdvisory, "plan_layout description must state advisory limits + confirm");
        assertEquals(1024, planSchema.path("properties").path("footprint")
            .path("properties").path("dx").path("maximum").asInt(), "raised hard maxima reach the endpoint schema");
        assertTrue(planSchema.path("properties").has("confirm"));
    }

    @Test
    void toolsCallSessionStartReturnsContent() throws Exception {
        String call = "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"session_start\","
            + "\"arguments\":{\"name\":\"a\",\"origin\":[0,64,0],\"rotation\":0,\"extent\":{\"dx\":8,\"dy\":4,\"dz\":8}}}}";
        HttpResponse<String> r = post(call, true);
        JsonNode body = MAPPER.readTree(r.body());
        String text = body.path("result").path("content").get(0).path("text").asText();
        assertTrue(text.contains("\"id\""));
    }

    @Test
    void searchRegistryCallReturnsFilteredIds() throws Exception {
        String call = "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"search_registry\","
            + "\"arguments\":{\"kind\":\"block\",\"query\":\"stairs\"}}}";
        HttpResponse<String> r = post(call, true);
        JsonNode body = MAPPER.readTree(r.body());
        String text = body.path("result").path("content").get(0).path("text").asText();
        assertTrue(text.contains("\"minecraft:oak_stairs\""));
        assertTrue(text.contains("\"total\":1"));
    }

    @Test
    void searchRegistryServesItemAndDimensionKinds() throws Exception {
        String item = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{\"name\":\"search_registry\","
            + "\"arguments\":{\"kind\":\"item\",\"query\":\"sword\"}}}";
        JsonNode itemBody = MAPPER.readTree(post(item, true).body());
        String itemText = itemBody.path("result").path("content").get(0).path("text").asText();
        assertTrue(itemText.contains("\"minecraft:stone_sword\""));
        assertTrue(itemText.contains("\"total\":1"));

        String dim = "{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"tools/call\",\"params\":{\"name\":\"search_registry\","
            + "\"arguments\":{\"kind\":\"dimension\"}}}";
        JsonNode dimBody = MAPPER.readTree(post(dim, true).body());
        String dimText = dimBody.path("result").path("content").get(0).path("text").asText();
        assertTrue(dimText.contains("\"minecraft:overworld\""));
        assertTrue(dimText.contains("\"total\":3"));
    }

    @Test
    void buildGuideServesChecklistWithoutSession() throws Exception {
        String call = "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\",\"params\":{\"name\":\"build_guide\","
            + "\"arguments\":{\"topic\":\"lighting\"}}}";
        HttpResponse<String> r = post(call, true);
        JsonNode body = MAPPER.readTree(r.body());
        assertFalse(body.path("result").path("isError").asBoolean(false));
        String text = body.path("result").path("content").get(0).path("text").asText();
        assertTrue(text.contains("\"topic\":\"lighting\""));
        assertTrue(text.contains("6-8 blocks"));

        String all = "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"tools/call\",\"params\":{\"name\":\"build_guide\",\"arguments\":{}}}";
        JsonNode allBody = MAPPER.readTree(post(all, true).body());
        String allText = allBody.path("result").path("content").get(0).path("text").asText();
        assertTrue(allText.contains("\"topics\""));
        assertTrue(allText.contains("composition"));
        assertTrue(allText.contains("verify_plan"));

        String bad = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{\"name\":\"build_guide\","
            + "\"arguments\":{\"topic\":\"nope\"}}}";
        JsonNode badBody = MAPPER.readTree(post(bad, true).body());
        assertTrue(badBody.path("result").path("isError").asBoolean());
        String badText = badBody.path("result").path("content").get(0).path("text").asText();
        assertTrue(badText.contains("invalid_topic"));
        assertTrue(badText.contains("composition|palette|lighting|proportions|detailing|loop"));
    }

    @Test
    void planLayoutNeedsConfirmationOverHttp() throws Exception {
        String plan = "{\"origin\":[0,64,0],\"footprint\":{\"dx\":300,\"dz\":23},\"floors\":1,"
            + "\"floor_height\":5,\"materials\":{\"wall\":\"minecraft:white_concrete\","
            + "\"floor\":\"minecraft:smooth_stone\"},\"corridor_width\":3,"
            + "\"room\":{\"dx\":10,\"dz\":9},\"window_spacing\":10}";
        String call = "{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"tools/call\",\"params\":"
            + "{\"name\":\"plan_layout\",\"arguments\":" + plan + "}}";
        JsonNode body = MAPPER.readTree(post(call, true).body());
        assertFalse(body.path("result").path("isError").asBoolean(false));
        String text = body.path("result").path("content").get(0).path("text").asText();
        assertTrue(text.contains("\"code\":\"needs_confirmation\""));
        assertTrue(text.contains("\"param\":\"footprint.dx\""));
        assertTrue(text.contains("\"recommended\":256"));
    }

    @Test
    void unknownMethodReturnsJsonRpcError() throws Exception {
        HttpResponse<String> r = post("{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"nope\"}", true);
        assertEquals(-32601, MAPPER.readTree(r.body()).path("error").path("code").asInt());
    }

    @Test
    void rotateTokenInvalidatesOldToken() throws Exception {
        endpoint.rotateToken("new-token");
        HttpResponse<String> old = post("{\"jsonrpc\":\"2.0\",\"id\":10,\"method\":\"ping\"}", true);
        assertEquals(401, old.statusCode());
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + endpoint.port() + "/mcp"))
            .header("content-type", "application/json")
            .header("Authorization", "Bearer new-token")
            .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":11,\"method\":\"ping\"}"))
            .build();
        assertEquals(200, http.send(req, HttpResponse.BodyHandlers.ofString()).statusCode());
    }
}
