package mcai.core.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import mcai.core.DeniedBlocks;
import org.junit.jupiter.api.Test;

class ToolRouterTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final class Harness {
        final SessionRegistry sessions = new SessionRegistry(256, 128, 256, 60_000);
        final OpJournal journal = new OpJournal();
        final AtomicInteger applied = new AtomicInteger();
        final AtomicInteger kicks = new AtomicInteger();
        final ToolRouter router;
        private List<String> heightmapLines = List.of("zz", "zz");

        void setHeightmap(List<String> lines) {
            this.heightmapLines = lines;
        }

        Harness(int fineEditMax, long bulkCap) {
            ToolRouter.Applier applier = (sid, op, s) -> {
                journal.ack(sid, op.seq(), "applied", null);
                applied.incrementAndGet();
            };
            ToolRouter.HeightmapProvider hm = s -> heightmapLines;
            router = new ToolRouter(sessions, journal, applier, sid -> kicks.incrementAndGet(), hm, () -> 0L, fineEditMax, bulkCap);
            // v0.15.0 flipped the release default to askeverytime; direct-call fixtures stay on fullaccess.
            router.setAccessMode(mcai.core.AccessMode.FULL_ACCESS);
        }

        JsonNode ok(String tool, String json) throws Exception {
            ToolRouter.Result r = router.handle(tool, MAPPER.readTree(json));
            if (!r.ok()) throw new AssertionError(tool + " failed: " + r.error() + " [" + r.code() + "]");
            return r.body();
        }

        ToolRouter.Result err(String tool, String json) throws Exception {
            return router.handle(tool, MAPPER.readTree(json));
        }

        String start(String name, int x) throws Exception {
            return ok("session_start", "{\"name\":\"" + name + "\",\"origin\":[" + x + ",64,0],\"rotation\":0,"
                + "\"extent\":{\"dx\":8,\"dy\":4,\"dz\":8}}").path("id").asText();
        }

        final Map<String, String> blocks = new HashMap<>();
        final List<DeepRead.EntityRow> entityRows = new ArrayList<>();
        final Map<String, String> biomeAt = new HashMap<>();

        void put(int x, int y, int z, String block) {
            blocks.put(x + "," + y + "," + z, block);
        }

        void wireMap() {
            DeepRead.Source src = (x, y, z) -> blocks.get(x + "," + y + "," + z);
            router.setMapReader(new Providers.MapRead() {
                @Override
                public ObjectNode findBlocks(int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                             List<String> ids) {
                    return DeepRead.find(src, minX, minY, minZ, maxX, maxY, maxZ, ids);
                }

                @Override
                public ObjectNode entities(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
                    List<DeepRead.EntityRow> rows = new ArrayList<>();
                    int total = 0;
                    for (DeepRead.EntityRow row : entityRows) {
                        if (row.x() < minX || row.x() > maxX || row.y() < minY || row.y() > maxY
                            || row.z() < minZ || row.z() > maxZ) continue;
                        total++;
                        if (rows.size() < DeepRead.ENTITY_LIMIT) rows.add(row);
                    }
                    return DeepRead.entitiesReply(rows, total);
                }

                @Override
                public ObjectNode biome(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
                    Map<String, Integer> counts = new HashMap<>();
                    for (int x = minX; x <= maxX; x++) {
                        for (int z = minZ; z <= maxZ; z++) {
                            counts.merge(biomeAt.getOrDefault(x + "," + z, "minecraft:plains"), 1, Integer::sum);
                        }
                    }
                    return DeepRead.biomeReply(counts);
                }
            });
        }

        void wireDeep() {
            wireMap();
            DeepRead.Source src = (x, y, z) -> blocks.get(x + "," + y + "," + z);
            router.setDeepReader(new Providers.Deep() {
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
        }

        final Map<String, Map<String, List<String>>> stateCatalog = new HashMap<>();

        void wireStates() {
            DeepRead.Source src = (x, y, z) -> blocks.get(x + "," + y + "," + z);
            stateCatalog.put("minecraft:oak_stairs", Map.of(
                "facing", List.of("north", "east", "south", "west"),
                "half", List.of("top", "bottom"),
                "shape", List.of("straight", "inner_left", "inner_right", "outer_left", "outer_right"),
                "waterlogged", List.of("true", "false")));
            router.setStateEditor(new Providers.BlockStates() {
                @Override
                public ObjectNode read(int x, int y, int z) {
                    return DeepRead.blockJson(src, x, y, z);
                }

                @Override
                public ObjectNode describe(String blockId) {
                    Map<String, List<String>> props = stateCatalog.get(blockId);
                    if (props == null) return null;
                    ObjectNode out = MAPPER.createObjectNode();
                    out.put("block", blockId);
                    out.put("value_limit", 64);
                    ArrayNode arr = out.putArray("properties");
                    for (Map.Entry<String, List<String>> e : new java.util.TreeMap<>(props).entrySet()) {
                        ObjectNode entry = arr.addObject();
                        entry.put("name", e.getKey());
                        ArrayNode values = entry.putArray("values");
                        e.getValue().forEach(values::add);
                    }
                    return out;
                }
            });
        }
    }

    @Test
    void sessionStartAndOverlap() throws Exception {
        Harness h = new Harness(2, 100_000);
        JsonNode s = h.ok("session_start", "{\"name\":\"a\",\"origin\":[0,64,0],\"rotation\":0,\"extent\":{\"dx\":8,\"dy\":4,\"dz\":8}}");
        assertNotNull(s.path("id").asText());
        assertTrue(s.path("capabilities").has("topdown_png"));
        ToolRouter.Result over = h.err("session_start", "{\"name\":\"b\",\"origin\":[4,64,0],\"rotation\":0,\"extent\":{\"dx\":8,\"dy\":4,\"dz\":8}}");
        assertFalse(over.ok());
        assertEquals("session_overlap", over.code());
    }

    @Test
    void buildGuideServesTopicsWithoutSessionAndRejectsUnknown() throws Exception {
        Harness h = new Harness(2, 100_000);
        JsonNode all = h.ok("build_guide", "{}");
        assertEquals(6, all.path("topics").size());
        assertEquals("composition", all.path("topics").get(0).asText());
        assertTrue(all.path("content").asText().contains("verify_plan"));
        assertTrue(all.path("content").asText().contains("apply_ops"));
        JsonNode one = h.ok("build_guide", "{\"topic\":\"proportions\"}");
        assertEquals("proportions", one.path("topic").asText());
        assertTrue(one.path("content").asText().contains("Doorway 1x2"));
        ToolRouter.Result bad = h.err("build_guide", "{\"topic\":\"nope\"}");
        assertEquals("invalid_topic", bad.code());
        assertTrue(bad.error().contains("composition|palette|lighting|proportions|detailing|loop"));
    }

    @Test
    void searchRegistryFiltersPagesAndValidates() throws Exception {
        Harness h = new Harness(2, 100_000);
        JsonNode empty = h.ok("search_registry", "{\"kind\":\"block\",\"query\":\"stairs\"}");
        assertEquals(0, empty.path("total").asInt());
        h.router.setRegistryProvider(kind -> switch (kind) {
            case "entity" -> List.of("minecraft:cow", "minecraft:armor_stand");
            case "item" -> List.of("minecraft:stick", "minecraft:stone_sword", "minecraft:diamond_sword");
            case "dimension" -> List.of("minecraft:overworld", "minecraft:the_end", "minecraft:the_nether");
            default -> List.of("minecraft:oak_stairs", "minecraft:stone", "minecraft:stone_brick_stairs");
        });
        JsonNode stairs = h.ok("search_registry", "{\"kind\":\"block\",\"query\":\"stairs\"}");
        assertEquals(2, stairs.path("total").asInt());
        assertEquals("minecraft:oak_stairs", stairs.path("ids").get(0).asText());
        JsonNode paged = h.ok("search_registry", "{\"kind\":\"block\",\"query\":\"stairs\",\"limit\":1,\"page\":1}");
        assertEquals(1, paged.path("ids").size());
        assertFalse(paged.path("has_more").asBoolean());
        JsonNode browse = h.ok("search_registry", "{\"kind\":\"block\"}");
        assertEquals(3, browse.path("total").asInt());
        JsonNode entity = h.ok("search_registry", "{\"kind\":\"entity\",\"query\":\"cow\"}");
        assertEquals("minecraft:cow", entity.path("ids").get(0).asText());
        JsonNode item = h.ok("search_registry", "{\"kind\":\"item\",\"query\":\"sword\"}");
        assertEquals(2, item.path("total").asInt());
        assertEquals("minecraft:diamond_sword", item.path("ids").get(0).asText());
        JsonNode itemPaged = h.ok("search_registry", "{\"kind\":\"item\",\"query\":\"sword\",\"limit\":1,\"page\":1}");
        assertEquals("minecraft:stone_sword", itemPaged.path("ids").get(0).asText());
        assertFalse(itemPaged.path("has_more").asBoolean());
        JsonNode itemMiss = h.ok("search_registry", "{\"kind\":\"item\",\"query\":\"bucket\"}");
        assertEquals(0, itemMiss.path("total").asInt());
        assertEquals(0, itemMiss.path("ids").size());
        JsonNode dimension = h.ok("search_registry", "{\"kind\":\"dimension\",\"query\":\"nether\"}");
        assertEquals("minecraft:the_nether", dimension.path("ids").get(0).asText());
        JsonNode dimensionBrowse = h.ok("search_registry", "{\"kind\":\"dimension\"}");
        assertEquals(3, dimensionBrowse.path("total").asInt());
        assertEquals("schema", h.err("search_registry", "{\"kind\":\"nope\"}").code());
    }

    @Test
    void fillBoxTicketDrainAndExtentGuard() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("a", 0);
        JsonNode fill = h.ok("fill_box", "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[0,64,0],\"max\":[1,64,1]},\"block\":\"minecraft:stone\"}");
        assertTrue(fill.path("ticket_id").asText().startsWith(sid));
        h.router.drain(sid);
        assertEquals(1, h.applied.get());
        assertEquals(0, h.journal.depth(sid));
        ToolRouter.Result out = h.err("fill_box", "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[0,64,0],\"max\":[9,64,0]},\"block\":\"minecraft:stone\"}");
        assertEquals("out_of_extent", out.code());
    }

    @Test
    void replaceBlocksEnqueuesInExtentAndDrains() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("a", 0);
        JsonNode rep = h.ok("replace_blocks", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[1,64,1]},"
            + "\"from\":\"minecraft:grass_block\",\"to\":\"minecraft:dirt\"}");
        assertTrue(rep.path("ticket_id").asText().startsWith(sid));
        assertEquals(1, h.journal.depth(sid));
        h.router.drain(sid);
        assertEquals(1, h.applied.get());
        assertEquals(0, h.journal.depth(sid));
    }

    @Test
    void replaceBlocksRejectsOutOfExtentBox() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("a", 0);
        ToolRouter.Result out = h.err("replace_blocks", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[9,64,0]},"
            + "\"from\":\"minecraft:grass_block\",\"to\":\"minecraft:dirt\"}");
        assertEquals("out_of_extent", out.code());
    }

    @Test
    void replaceBlocksChunksCarryFromAndTo() throws Exception {
        Harness h = new Harness(2, ToolRouter.DEFAULT_BULK_CALL_CAP);
        String sid = h.ok("session_start", "{\"name\":\"big\",\"origin\":[0,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":64,\"dy\":64,\"dz\":64}}").path("id").asText();
        JsonNode body = h.ok("replace_blocks", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[63,127,63]},"
            + "\"from\":[\"minecraft:grass_block\",\"minecraft:stone\"],\"to\":\"minecraft:dirt\"}");
        assertEquals(128, body.path("chunks").asInt());
        List<OpJournal.JOp> ops = h.journal.queued(sid);
        assertEquals(128, ops.size());
        for (OpJournal.JOp op : ops) {
            assertEquals("replace_blocks", op.type());
            JsonNode payload = op.payload();
            assertTrue(payload.path("from").isArray());
            assertEquals(2, payload.path("from").size());
            assertEquals("minecraft:grass_block", payload.path("from").get(0).asText());
            assertEquals("minecraft:dirt", payload.path("to").asText());
            JsonNode b = payload.path("box");
            long vol = (long) (b.path("max").get(0).asInt() - b.path("min").get(0).asInt() + 1)
                * (b.path("max").get(1).asInt() - b.path("min").get(1).asInt() + 1)
                * (b.path("max").get(2).asInt() - b.path("min").get(2).asInt() + 1);
            assertTrue(vol <= ToolRouter.CHUNK_BLOCKS, "chunk volume " + vol);
        }
        assertEquals(0, ops.get(0).payload().path("box").path("min").get(2).asInt());
        assertEquals(63, ops.get(ops.size() - 1).payload().path("box").path("max").get(0).asInt());
    }

    @Test
    void queueControlPausesJournalAndResumeKicksDrainer() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("a", 0);
        h.ok("queue_control", "{\"session_id\":\"" + sid + "\",\"action\":\"pause\"}");
        assertTrue(h.journal.isPaused(sid));
        h.ok("fill_box", "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[0,64,0],\"max\":[1,64,1]},\"block\":\"minecraft:stone\"}");
        assertEquals(1, h.journal.depth(sid));
        int kicksBefore = h.kicks.get();
        h.ok("queue_control", "{\"session_id\":\"" + sid + "\",\"action\":\"resume\"}");
        assertFalse(h.journal.isPaused(sid));
        assertEquals(kicksBefore + 1, h.kicks.get(), "resume must re-kick the drainer");
        h.router.drain(sid);
        assertEquals(1, h.applied.get());
        assertEquals(0, h.journal.depth(sid));
    }

    @Test
    void queueControlCancelClearsJournalAndPause() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("a", 0);
        h.ok("queue_control", "{\"session_id\":\"" + sid + "\",\"action\":\"pause\"}");
        h.ok("fill_box", "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[0,64,0],\"max\":[1,64,1]},\"block\":\"minecraft:stone\"}");
        h.ok("queue_control", "{\"session_id\":\"" + sid + "\",\"action\":\"cancel\"}");
        assertFalse(h.journal.isPaused(sid), "cancel must clear the pause flag");
        assertEquals(0, h.journal.depth(sid));
    }

    @Test
    void readProvidersExposePlayersAndWorld() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("a", 0);
        h.router.setPlayerProvider(() -> List.of(java.util.Map.of("name", "Alice", "x", 1.5, "y", 64.0, "z", -2.5)));
        h.router.setWorldProvider(() -> java.util.Map.of("time", 1000L, "weather", "rain"));
        JsonNode players = h.ok("get_players", "{\"session_id\":\"" + sid + "\"}");
        assertEquals("Alice", players.path("players").get(0).path("name").asText());
        JsonNode world = h.ok("get_world_state", "{\"session_id\":\"" + sid + "\"}");
        assertEquals("rain", world.path("world").path("weather").asText());
    }

    @Test
    void readToolsUseWiredProviders() throws Exception {
        Harness h = new Harness(2, 100_000);
        h.router.setPlayerProvider(() -> java.util.List.of(java.util.Map.of(
            "name", "Steve", "dimension", "overworld", "x", 1.5, "y", 64.0, "z", -3.5, "health", 20.0)));
        h.router.setWorldProvider(() -> java.util.Map.of("time", 6000L, "weather", "rain"));
        JsonNode players = h.ok("get_players", "{}");
        assertEquals(1, players.path("players").size());
        assertEquals("Steve", players.path("players").get(0).path("name").asText());
        assertEquals(64.0, players.path("players").get(0).path("y").asDouble());
        JsonNode world = h.ok("get_world_state", "{}");
        assertEquals(6000L, world.path("world").path("time").asLong());
        assertEquals("rain", world.path("world").path("weather").asText());
    }

    @Test
    void fineEditQuotaEnforced() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("a", 0);
        h.ok("set_block", "{\"session_id\":\"" + sid + "\",\"pos\":[0,64,0],\"block\":\"minecraft:stone\"}");
        h.ok("set_block", "{\"session_id\":\"" + sid + "\",\"pos\":[1,64,0],\"block\":\"minecraft:stone\"}");
        ToolRouter.Result third = h.err("set_block", "{\"session_id\":\"" + sid + "\",\"pos\":[2,64,0],\"block\":\"minecraft:stone\"}");
        assertEquals("fine_edit_quota", third.code());
    }

    @Test
    void templatesRegisterAndGatePaste() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("a", 0);
        h.ok("save_template", "{\"session_id\":\"" + sid + "\",\"name\":\"shed\",\"region\":{\"min\":[0,64,0],\"max\":[1,64,1]}}");
        assertTrue(h.router.templates().contains("shed"));
        h.ok("paste_template", "{\"session_id\":\"" + sid + "\",\"template\":\"shed\",\"anchor\":[4,64,4]}");
        ToolRouter.Result unknown = h.err("paste_template", "{\"session_id\":\"" + sid + "\",\"template\":\"nope\",\"anchor\":[0,64,0]}");
        assertEquals("unknown_template", unknown.code());
    }

    @Test
    void statusQueueControlAndSessionEnd() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("a", 0);
        JsonNode st = h.ok("get_status", "{}");
        assertEquals(sid, st.path("sessions").get(0).path("id").asText());
        h.ok("fill_box", "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[0,64,0],\"max\":[1,64,1]},\"block\":\"minecraft:stone\"}");
        assertEquals(1, h.journal.depth(sid));
        h.ok("queue_control", "{\"session_id\":\"" + sid + "\",\"action\":\"cancel\"}");
        assertEquals(0, h.journal.depth(sid));
        h.ok("session_end", "{\"session_id\":\"" + sid + "\",\"keep_blocks\":true}");
        ToolRouter.Result after = h.err("fill_box", "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[0,64,0],\"max\":[1,64,1]},\"block\":\"minecraft:stone\"}");
        assertEquals("session_inactive", after.code());
    }

    @Test
    void statusExposesRecentErrorsFromProviderAndBoundsToThree() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("a", 0);
        JsonNode before = h.ok("get_status", "{}");
        assertFalse(before.path("sessions").get(0).has("recent_errors"), "no provider -> no field");

        h.router.setErrorProvider(s -> List.of(
            new Providers.RecentError(5, "set_block", "denied_block", "denied_block:minecraft:bedrock"),
            new Providers.RecentError(6, "spawn_display", "display_unsupported", "display_unsupported"),
            new Providers.RecentError(7, "summon_mob", "entity_decor_unsupported", "entity_decor_unsupported: minecraft:cow"),
            new Providers.RecentError(8, "paste_template", "unknown_template", "unknown_template"),
            new Providers.RecentError(9, "undo_last", "nothing_to_undo", "nothing_to_undo")));
        JsonNode errs = h.ok("get_status", "{}").path("sessions").get(0).path("recent_errors");
        assertEquals(3, errs.size(), "payload stays bounded to the newest three");
        assertEquals(7, errs.get(0).path("seq").asLong());
        assertEquals("summon_mob", errs.get(0).path("op").asText());
        assertEquals("entity_decor_unsupported", errs.get(0).path("code").asText());
        assertEquals("entity_decor_unsupported: minecraft:cow", errs.get(0).path("message").asText());
        assertEquals(9, errs.get(2).path("seq").asLong());
    }

    @Test
    void heightmapAndPngFallback() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("a", 0);
        JsonNode hm = h.ok("get_heightmap", "{\"session_id\":\"" + sid + "\"}");
        assertEquals(2, hm.path("lines").size());
        JsonNode png = h.ok("capture_view", "{\"session_id\":\"" + sid + "\",\"mode\":\"topdown_png\"}");
        assertEquals("topdown_png", png.path("mode").asText());
        String b64 = png.path("png_base64").asText();
        assertFalse(b64.isEmpty());
        byte[] bytes = java.util.Base64.getDecoder().decode(b64);
        assertEquals((byte) 0x89, bytes[0]);
        assertEquals('P', bytes[1]);
        assertEquals('N', bytes[2]);
        assertEquals('G', bytes[3]);
        assertEquals(8, png.path("width").asInt());
        assertEquals(16, png.path("height").asInt());
        assertEquals(2, png.path("rows").asInt());
        assertEquals(1, png.path("cols").asInt());
        assertEquals(8.0, png.path("scale").asDouble(), 1e-9);
        assertEquals(512, png.path("max_size").asInt());
        assertFalse(png.path("downsampled").asBoolean());
        assertNull(png.get("error"));
    }

    @Test
    void clearEntitiesDefaultsToItemsAndOrbsAndValidates() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("a", 0);
        List<String> seenTypes = new ArrayList<>();
        h.router.setEntityClear((minX, minY, minZ, maxX, maxY, maxZ, types, includeNamed, limit) -> {
            seenTypes.addAll(types);
            ObjectNode out = MAPPER.createObjectNode();
            out.put("removed", 2);
            ObjectNode by = out.putObject("by_type");
            by.put("minecraft:item", 2);
            out.put("truncated", false);
            return out;
        });
        JsonNode out = h.ok("clear_entities", "{\"session_id\":\"" + sid + "\"}");
        assertEquals(2, out.path("removed").asInt());
        assertEquals(List.of("minecraft:item", "minecraft:experience_orb"), seenTypes);
        ToolRouter.Result bad = h.err("clear_entities",
            "{\"session_id\":\"" + sid + "\",\"types\":[\"bad id\"]}");
        assertEquals("schema", bad.code());
        ToolRouter.Result outside = h.err("clear_entities",
            "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[0,64,0],\"max\":[9,64,0]}}");
        assertEquals("out_of_extent", outside.code());
        ToolRouter.Result limit = h.err("clear_entities",
            "{\"session_id\":\"" + sid + "\",\"limit\":999}");
        assertEquals("schema", limit.code());
    }

    @Test
    void heightmapAndCaptureViewCropToRegion() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("a", 0);
        List<String> grid = new ArrayList<>();
        for (int z = 0; z < 8; z++) {
            StringBuilder sb = new StringBuilder();
            for (int x = 0; x < 8; x++) {
                sb.append(String.format("%2s", Integer.toString(10 + x + z * 8, 36)).replace(' ', '0'));
            }
            grid.add(sb.toString());
        }
        h.setHeightmap(grid);
        JsonNode hm = h.ok("get_heightmap",
            "{\"session_id\":\"" + sid + "\",\"region\":{\"min\":[2,64,3],\"max\":[4,67,5]}}");
        assertEquals(3, hm.path("lines").size());
        for (int z = 0; z < 3; z++) {
            assertEquals(grid.get(3 + z).substring(4, 10), hm.path("lines").get(z).asText());
        }
        JsonNode png = h.ok("capture_view",
            "{\"session_id\":\"" + sid + "\",\"mode\":\"topdown_png\",\"region\":{\"min\":[2,64,3],\"max\":[4,67,5]}}");
        assertEquals(3, png.path("rows").asInt());
        assertEquals(3, png.path("cols").asInt());
        ToolRouter.Result outside = h.err("get_heightmap",
            "{\"session_id\":\"" + sid + "\",\"region\":{\"min\":[7,64,7],\"max\":[9,67,9]}}");
        assertEquals("out_of_extent", outside.code());
    }

    @Test
    void captureViewCapsLargeTopdownPng() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("a", 0);
        List<String> big = new ArrayList<>();
        for (int z = 0; z < 80; z++) {
            StringBuilder sb = new StringBuilder();
            for (int x = 0; x < 80; x++) {
                sb.append(String.format("%2s", Integer.toString(40 + (x + z) % 7, 36)).replace(' ', '0'));
            }
            big.add(sb.toString());
        }
        h.setHeightmap(big);
        JsonNode png = h.ok("capture_view", "{\"session_id\":\"" + sid + "\",\"mode\":\"topdown_png\"}");
        assertEquals(512, png.path("width").asInt());
        assertEquals(512, png.path("height").asInt());
        assertEquals(80, png.path("rows").asInt());
        assertEquals(80, png.path("cols").asInt());
        assertEquals(6.4, png.path("scale").asDouble(), 1e-9);
        assertTrue(png.path("downsampled").asBoolean());
        byte[] bytes = java.util.Base64.getDecoder().decode(png.path("png_base64").asText());
        int width = ((bytes[16] & 0xff) << 24) | ((bytes[17] & 0xff) << 16) | ((bytes[18] & 0xff) << 8) | (bytes[19] & 0xff);
        assertEquals(512, width, "PNG IHDR width matches metadata");

        JsonNode small = h.ok("capture_view",
            "{\"session_id\":\"" + sid + "\",\"mode\":\"topdown_png\",\"max_size\":64}");
        assertEquals(64, small.path("width").asInt());
        assertEquals(64, small.path("height").asInt());
        assertEquals(0.8, small.path("scale").asDouble(), 1e-9);
        assertTrue(small.path("downsampled").asBoolean());
    }

    @Test
    void captureViewRejectsOutOfRangeMaxSize() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("a", 0);
        ToolRouter.Result tooSmall = h.err("capture_view",
            "{\"session_id\":\"" + sid + "\",\"mode\":\"topdown_png\",\"max_size\":16}");
        assertFalse(tooSmall.ok());
        assertEquals("schema", tooSmall.code());
        ToolRouter.Result tooBig = h.err("capture_view",
            "{\"session_id\":\"" + sid + "\",\"mode\":\"topdown_png\",\"max_size\":2048}");
        assertFalse(tooBig.ok());
        assertEquals("schema", tooBig.code());
        ToolRouter.Result fractional = h.err("capture_view",
            "{\"session_id\":\"" + sid + "\",\"mode\":\"topdown_png\",\"max_size\":64.5}");
        assertFalse(fractional.ok());
        assertEquals("schema", fractional.code());
    }

    @Test
    void fillBoxSplitsLargeCallsIntoBoundedChunks() throws Exception {
        Harness h = new Harness(2, ToolRouter.DEFAULT_BULK_CALL_CAP);
        String sid = h.ok("session_start", "{\"name\":\"big\",\"origin\":[0,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":64,\"dy\":64,\"dz\":64}}").path("id").asText();
        JsonNode body = h.ok("fill_box", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[63,127,63]},\"block\":\"minecraft:stone\"}");
        assertEquals(128, body.path("chunks").asInt());
        assertEquals(262_144, body.path("blocks").asLong());
        assertEquals(body.path("seq").asLong() + 127, body.path("seq_end").asLong());
        assertEquals(128, h.journal.depth(sid));
        for (OpJournal.JOp op : h.journal.queued(sid)) {
            JsonNode b = op.payload().path("box");
            long vol = (long) (b.path("max").get(0).asInt() - b.path("min").get(0).asInt() + 1)
                * (b.path("max").get(1).asInt() - b.path("min").get(1).asInt() + 1)
                * (b.path("max").get(2).asInt() - b.path("min").get(2).asInt() + 1);
            assertTrue(vol <= ToolRouter.CHUNK_BLOCKS, "chunk volume " + vol);
        }
    }

    @Test
    void cloneRegionChunksShiftDstAndValidateIt() throws Exception {
        Harness h = new Harness(2, ToolRouter.DEFAULT_BULK_CALL_CAP);
        String sid = h.ok("session_start", "{\"name\":\"big\",\"origin\":[0,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":64,\"dy\":64,\"dz\":64}}").path("id").asText();
        ToolRouter.Result bad = h.err("clone_region", "{\"session_id\":\"" + sid + "\","
            + "\"src\":{\"min\":[0,64,0],\"max\":[63,127,63]},\"dst\":[200,64,0]}");
        assertEquals("out_of_extent", bad.code());
        JsonNode body = h.ok("clone_region", "{\"session_id\":\"" + sid + "\","
            + "\"src\":{\"min\":[0,64,0],\"max\":[63,127,63]},\"dst\":[0,64,0]}");
        assertEquals(128, body.path("chunks").asInt());
        List<OpJournal.JOp> ops = h.journal.queued(sid);
        JsonNode firstDst = ops.get(0).payload().path("dst");
        JsonNode lastDst = ops.get(ops.size() - 1).payload().path("dst");
        assertEquals(0, firstDst.get(0).asInt());
        assertEquals(0, firstDst.get(2).asInt());
        assertEquals(63, lastDst.get(0).asInt());
    }

    @Test
    void composeZoneEnqueuesPastePerPlacementAndValidates() throws Exception {
        Harness h = new Harness(2, 100_000);
        h.router.registerBuiltinTemplate("hut-8x8");
        h.router.registerBuiltinTemplate("walkway-4x16");
        String sid = h.start("a", 0);
        JsonNode body = h.ok("compose_zone", "{\"session_id\":\"" + sid + "\",\"placements\":["
            + "{\"template\":\"hut-8x8\",\"anchor\":[0,64,0]},"
            + "{\"template\":\"walkway-4x16\",\"anchor\":[7,64,0]}]}");
        assertEquals(2, body.path("placements").asInt());
        assertEquals(body.path("seq").asLong() + 1, body.path("seq_end").asLong());
        assertEquals(2, h.journal.depth(sid));
        List<OpJournal.JOp> ops = h.journal.queued(sid);
        assertEquals("paste_template", ops.get(0).type());
        assertEquals("hut-8x8", ops.get(0).payload().path("template").asText());
        assertEquals(7, ops.get(1).payload().path("anchor").get(0).asInt());
        assertEquals("unknown_template", h.err("compose_zone", "{\"session_id\":\"" + sid + "\",\"placements\":[{\"template\":\"nope\",\"anchor\":[0,64,0]}]}").code());
        assertEquals("out_of_extent", h.err("compose_zone", "{\"session_id\":\"" + sid + "\",\"placements\":[{\"template\":\"hut-8x8\",\"anchor\":[100,64,0]}]}").code());
    }

    @Test
    void saveTemplateRegionIsBoundedToModuleScale() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.ok("session_start", "{\"name\":\"big\",\"origin\":[0,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":64,\"dy\":64,\"dz\":64}}").path("id").asText();
        assertEquals("op_too_large", h.err("save_template", "{\"session_id\":\"" + sid + "\","
            + "\"name\":\"too-big\",\"region\":{\"min\":[0,64,0],\"max\":[63,127,63]}}").code());
        assertTrue(h.ok("save_template", "{\"session_id\":\"" + sid + "\","
            + "\"name\":\"ok-module\",\"region\":{\"min\":[0,64,0],\"max\":[15,79,15]}}")
            .path("seq").asLong() > 0);
    }

    @Test
    void applyOpsJournalsPerOpInOrderAndStopsAtFirstError() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("a", 0);
        JsonNode body = h.ok("apply_ops", "{\"session_id\":\"" + sid + "\",\"ops\":["
            + "{\"op\":\"fill_box\",\"box\":{\"min\":[0,64,0],\"max\":[1,64,1]},\"block\":\"minecraft:stone\"},"
            + "{\"op\":\"set_block\",\"pos\":[2,64,2],\"block\":\"minecraft:dirt\"},"
            + "{\"op\":\"fill_box\",\"box\":{\"min\":[99,64,0],\"max\":[99,64,1]},\"block\":\"minecraft:stone\"},"
            + "{\"op\":\"set_block\",\"pos\":[3,64,3],\"block\":\"minecraft:dirt\"}]}");
        assertEquals(2, body.path("executed").asInt());
        assertEquals(2, body.path("error_index").asInt());
        assertEquals("out_of_extent", body.path("code").asText());
        assertEquals(1, body.path("remaining").asInt());
        assertEquals(2, h.journal.depth(sid), "one journal entry per accepted op");
        List<OpJournal.JOp> ops = h.journal.queued(sid);
        assertEquals("fill_box", ops.get(0).type());
        assertEquals("set_block", ops.get(1).type());
        assertEquals(1, h.kicks.get(), "the batch must kick the drainer exactly once");
        h.router.drain(sid);
        assertEquals(2, h.applied.get());
        assertEquals(0, h.journal.depth(sid));
    }

    @Test
    void applyOpsSuccessReportsExecutedSeqSpanAndJournalsEachOp() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("a", 0);
        JsonNode body = h.ok("apply_ops", "{\"session_id\":\"" + sid + "\",\"ops\":["
            + "{\"op\":\"fill_box\",\"box\":{\"min\":[0,64,0],\"max\":[1,64,1]},\"block\":\"minecraft:stone\"},"
            + "{\"op\":\"set_block\",\"pos\":[2,64,2],\"block\":\"minecraft:dirt\"},"
            + "{\"op\":\"fill_box\",\"box\":{\"min\":[0,64,4],\"max\":[1,64,5]},\"block\":\"minecraft:glass\"}]}");
        assertEquals(3, body.path("executed").asInt());
        assertEquals(0, body.path("remaining").asInt());
        assertEquals(1, body.path("seq").asLong());
        assertEquals(3, body.path("seq_end").asLong());
        assertEquals(3, h.journal.depth(sid));
        assertEquals(3, h.journal.queued(sid).size());
        h.router.drain(sid);
        assertEquals(3, h.applied.get());
    }

    @Test
    void applyOpsRejectsEmptyOversizedAndForeignOps() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("a", 0);
        assertEquals("schema", h.err("apply_ops",
            "{\"session_id\":\"" + sid + "\",\"ops\":[]}").code());
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 257; i++) {
            if (i > 0) many.append(',');
            many.append("{\"op\":\"set_block\",\"pos\":[0,64,0],\"block\":\"minecraft:dirt\"}");
        }
        assertEquals("schema", h.err("apply_ops",
            "{\"session_id\":\"" + sid + "\",\"ops\":[" + many + "]}").code());
        JsonNode partial = h.ok("apply_ops", "{\"session_id\":\"" + sid + "\",\"ops\":["
            + "{\"op\":\"set_block\",\"pos\":[0,64,0],\"block\":\"minecraft:dirt\"},"
            + "{\"op\":\"session_end\",\"keep_blocks\":true}]}");
        assertEquals(1, partial.path("executed").asInt());
        assertEquals(1, partial.path("error_index").asInt());
        assertEquals(0, partial.path("remaining").asInt());
        assertEquals(1, h.journal.depth(sid), "ops before the foreign op stay journaled");
        List<OpJournal.JOp> queued = h.journal.queued(sid);
        assertEquals("set_block", queued.get(0).type());
        assertEquals(1, h.journal.all(sid).size(), "foreign op is never journaled");
    }

    @Test
    void applyOpsStopsWhenFineEditQuotaRunsOutMidBatch() throws Exception {
        Harness h = new Harness(1, 100_000);
        String sid = h.start("a", 0);
        JsonNode body = h.ok("apply_ops", "{\"session_id\":\"" + sid + "\",\"ops\":["
            + "{\"op\":\"set_block\",\"pos\":[0,64,0],\"block\":\"minecraft:dirt\"},"
            + "{\"op\":\"set_block\",\"pos\":[1,64,0],\"block\":\"minecraft:dirt\"}]}");
        assertEquals(1, body.path("executed").asInt());
        assertEquals("fine_edit_quota", body.path("code").asText());
        assertEquals(1, body.path("error_index").asInt());
        assertEquals(1, h.journal.depth(sid));
    }

    @Test
    void applyOpsCountsChunkedFillAsOneExecutedOp() throws Exception {
        Harness h = new Harness(2, ToolRouter.DEFAULT_BULK_CALL_CAP);
        String sid = h.ok("session_start", "{\"name\":\"big\",\"origin\":[0,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":64,\"dy\":64,\"dz\":64}}").path("id").asText();
        JsonNode body = h.ok("apply_ops", "{\"session_id\":\"" + sid + "\",\"ops\":["
            + "{\"op\":\"fill_box\",\"box\":{\"min\":[0,64,0],\"max\":[63,127,63]},\"block\":\"minecraft:stone\"}]}");
        assertEquals(1, body.path("executed").asInt());
        assertEquals(128, h.journal.depth(sid), "chunks expand into separate journal entries");
        assertEquals(body.path("seq").asLong() + 127, body.path("seq_end").asLong());
    }

    @Test
    void bulkCallCapAppliesPerCall() throws Exception {
        Harness h = new Harness(2, 100);
        String sid = h.start("a", 0);
        ToolRouter.Result r = h.err("fill_box", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[7,67,7]},\"block\":\"minecraft:stone\"}");
        assertEquals("op_too_large", r.code());
    }

    @Test
    void spawnToolsRouteAndValidate() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("a", 0);
        JsonNode spawn = h.ok("spawn_armor_stand", "{\"session_id\":\"" + sid + "\",\"pos\":[1,64,1],\"pose\":\"sitting\"}");
        assertTrue(spawn.path("ticket_id").asText().startsWith(sid));
        assertEquals("out_of_extent", h.err("spawn_armor_stand",
            "{\"session_id\":\"" + sid + "\",\"pos\":[99,64,1]}").code());
        assertEquals("schema", h.err("spawn_display",
            "{\"session_id\":\"" + sid + "\",\"kind\":\"text\",\"pos\":[1,64,1]}").code());
        assertEquals("schema", h.err("summon_mob",
            "{\"session_id\":\"" + sid + "\",\"pos\":[1,64,1]}").code());
        h.ok("spawn_display", "{\"session_id\":\"" + sid + "\",\"kind\":\"text\",\"text\":\"hi\",\"pos\":[1,64,1]}");
        h.ok("spawn_item_frame", "{\"session_id\":\"" + sid + "\",\"pos\":[1,64,1],\"facing\":\"north\"}");
        h.ok("summon_mob", "{\"session_id\":\"" + sid + "\",\"pos\":[1,64,1],\"type\":\"minecraft:pig\",\"name\":\"Piggy\"}");
        h.router.drain(sid);
        assertEquals(4, h.applied.get());
    }

    @Test
    void wallRunCompilesToOneFillBoxWithWindowAndDoorHoles() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.ok("session_start", "{\"name\":\"w\",\"origin\":[0,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":16,\"dy\":8,\"dz\":8}}").path("id").asText();
        h.ok("wall_run", "{\"session_id\":\"" + sid + "\",\"from\":[0,64,0],\"to\":[9,64,0],\"axis\":\"x\","
            + "\"height\":4,\"material\":\"minecraft:stone_bricks\",\"openings\":["
            + "{\"offset\":2,\"width\":2,\"height\":2,\"type\":\"window\"},"
            + "{\"offset\":6,\"width\":1,\"height\":2,\"type\":\"door\"}]}");
        assertEquals(1, h.journal.depth(sid), "sugar must compile to exactly one base op");
        OpJournal.JOp op = h.journal.queued(sid).get(0);
        assertEquals("fill_box", op.type());
        JsonNode p = op.payload();
        assertEquals("minecraft:stone_bricks", p.path("block").asText());
        assertEquals(0, p.path("box").path("min").get(0).asInt());
        assertEquals(64, p.path("box").path("min").get(1).asInt());
        assertEquals(0, p.path("box").path("min").get(2).asInt());
        assertEquals(9, p.path("box").path("max").get(0).asInt());
        assertEquals(67, p.path("box").path("max").get(1).asInt());
        assertEquals(0, p.path("box").path("max").get(2).asInt(), "wall is one block thick");
        JsonNode holes = p.path("holes");
        assertEquals(2, holes.size());
        assertEquals(2, holes.get(0).path("min").get(0).asInt());
        assertEquals(65, holes.get(0).path("min").get(1).asInt(), "window starts one row above the base");
        assertEquals(3, holes.get(0).path("max").get(0).asInt());
        assertEquals(66, holes.get(0).path("max").get(1).asInt());
        assertEquals(6, holes.get(1).path("min").get(0).asInt());
        assertEquals(64, holes.get(1).path("min").get(1).asInt(), "door starts at the base row");
        assertEquals(6, holes.get(1).path("max").get(0).asInt());
        assertEquals(65, holes.get(1).path("max").get(1).asInt());
        h.router.drain(sid);
        assertEquals(1, h.applied.get());
    }

    @Test
    void wallRunSplitsIntoContiguousFillBoxSegmentsWhenOpeningsExceed16() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.ok("session_start", "{\"name\":\"split\",\"origin\":[0,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":64,\"dy\":8,\"dz\":8}}").path("id").asText();
        JsonNode body = h.ok("wall_run", "{\"session_id\":\"" + sid + "\",\"from\":[0,64,0],\"to\":[59,64,0],"
            + "\"axis\":\"x\",\"height\":5,\"material\":\"minecraft:white_concrete\","
            + "\"openings\":[" + plannerWideWallOpenings() + "]}");
        assertEquals(2, body.path("segments").asInt(), "21 openings split into two fill_box ops");
        List<OpJournal.JOp> ops = h.journal.queued(sid);
        assertEquals(2, ops.size());
        int total = 0;
        for (OpJournal.JOp op : ops) {
            assertEquals("fill_box", op.type());
            JsonNode p = op.payload();
            JsonNode holes = p.path("holes");
            assertTrue(holes.isArray() && holes.size() >= 1 && holes.size() <= 16, "holes " + holes.size());
            total += holes.size();
            for (JsonNode hole : holes) {
                assertTrue(hole.path("min").get(0).asInt() >= p.path("box").path("min").get(0).asInt(),
                    "hole starts inside its segment");
                assertTrue(hole.path("max").get(0).asInt() <= p.path("box").path("max").get(0).asInt(),
                    "hole ends inside its segment");
            }
        }
        assertEquals(21, total, "every opening lands in exactly one segment");
        JsonNode first = ops.get(0).payload().path("box");
        JsonNode second = ops.get(1).payload().path("box");
        assertEquals(0, first.path("min").get(0).asInt());
        assertEquals(43, first.path("max").get(0).asInt(), "16 sorted openings end at offset 43");
        assertEquals(first.path("max").get(0).asInt() + 1, second.path("min").get(0).asInt(),
            "segments join with no gap or overlap");
        assertEquals(59, second.path("max").get(0).asInt());
        assertEquals(16, ops.get(0).payload().path("holes").size());
        assertEquals(5, ops.get(1).payload().path("holes").size());
        assertEquals(64, first.path("min").get(1).asInt(), "every segment spans the full wall height");
        assertEquals(68, second.path("max").get(1).asInt());
        h.router.drain(sid);
        assertEquals(2, h.applied.get());
    }

    @Test
    void wallRunSplitsCorrectlyWithNegativeWorldCoordinates() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.ok("session_start", "{\"name\":\"neg\",\"origin\":[-530,64,-180],\"rotation\":0,"
            + "\"extent\":{\"dx\":80,\"dy\":16,\"dz\":40}}").path("id").asText();
        StringBuilder openings = new StringBuilder();
        for (int k = 0; k < 17; k++) {
            if (k > 0) openings.append(',');
            openings.append("{\"offset\":").append(k * 3)
                .append(",\"width\":1,\"height\":2,\"type\":\"window\"}");
        }
        JsonNode body = h.ok("wall_run", "{\"session_id\":\"" + sid + "\","
            + "\"from\":[-525,73,-170],\"to\":[-465,73,-170],\"axis\":\"x\",\"height\":4,"
            + "\"material\":\"minecraft:white_concrete\",\"openings\":[" + openings + "]}");
        assertEquals(2, body.path("segments").asInt(), "17 openings split into two fill_box ops");
        List<OpJournal.JOp> ops = h.journal.queued(sid);
        assertEquals(2, ops.size());
        JsonNode first = ops.get(0).payload().path("box");
        JsonNode second = ops.get(1).payload().path("box");
        assertEquals(-525, first.path("min").get(0).asInt());
        assertEquals(-480, first.path("max").get(0).asInt(), "16 openings end at offset 45");
        assertEquals(-479, second.path("min").get(0).asInt(), "segments join with no gap");
        assertEquals(-465, second.path("max").get(0).asInt());
        assertEquals(16, ops.get(0).payload().path("holes").size());
        assertEquals(1, ops.get(1).payload().path("holes").size());
        h.router.drain(sid);
        assertEquals(2, h.applied.get());
    }

    @Test
    void applyOpsAcceptsWallRunWithMoreThan16Openings() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.ok("session_start", "{\"name\":\"batchwide\",\"origin\":[0,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":64,\"dy\":8,\"dz\":8}}").path("id").asText();
        JsonNode body = h.ok("apply_ops", "{\"session_id\":\"" + sid + "\",\"ops\":["
            + "{\"op\":\"wall_run\",\"from\":[0,64,0],\"to\":[59,64,0],\"axis\":\"x\",\"height\":5,"
            + "\"material\":\"minecraft:white_concrete\",\"openings\":[" + plannerWideWallOpenings() + "]}]}");
        assertEquals(1, body.path("executed").asInt());
        assertEquals(0, body.path("remaining").asInt());
        assertFalse(body.has("error"), body.toString());
        List<OpJournal.JOp> ops = h.journal.queued(sid);
        assertEquals(2, ops.size(), "one journaled fill_box per segment");
        for (OpJournal.JOp op : ops) {
            assertEquals("fill_box", op.type());
            assertTrue(op.payload().path("holes").size() <= 16);
        }
    }

    /** plan_layout ground-floor front wall for dx=60, spacing=3: 20 windows + center door. */
    private static String plannerWideWallOpenings() {
        StringBuilder b = new StringBuilder();
        for (int o = 1; o <= 58; o += 3) {
            if (b.length() > 0) b.append(',');
            b.append("{\"offset\":").append(o).append(",\"width\":1,\"height\":2,\"type\":\"window\"}");
        }
        b.append(",{\"offset\":29,\"width\":1,\"height\":3,\"type\":\"door\"}");
        return b.toString();
    }

    @Test
    void wallRunOnZAxisCompilesAndOffsetsCountFromFrom() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("z", 0);
        h.ok("wall_run", "{\"session_id\":\"" + sid + "\",\"from\":[2,64,1],\"to\":[2,64,5],\"axis\":\"z\","
            + "\"height\":3,\"material\":\"minecraft:stone_bricks\",\"openings\":["
            + "{\"offset\":1,\"width\":1,\"height\":2,\"type\":\"door\"}]}");
        JsonNode p = h.journal.queued(sid).get(0).payload();
        assertEquals(2, p.path("box").path("min").get(0).asInt());
        assertEquals(1, p.path("box").path("min").get(2).asInt());
        assertEquals(2, p.path("box").path("max").get(0).asInt());
        assertEquals(5, p.path("box").path("max").get(2).asInt());
        assertEquals(66, p.path("box").path("max").get(1).asInt());
        JsonNode hole = p.path("holes").get(0);
        assertEquals(2, hole.path("min").get(0).asInt());
        assertEquals(64, hole.path("min").get(1).asInt());
        assertEquals(2, hole.path("min").get(2).asInt());
        assertEquals(2, hole.path("max").get(2).asInt());
        assertEquals(65, hole.path("max").get(1).asInt());
    }

    @Test
    void wallRunValidationRejectsBadGeometry() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.ok("session_start", "{\"name\":\"w\",\"origin\":[0,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":16,\"dy\":8,\"dz\":8}}").path("id").asText();
        assertEquals("schema", h.err("wall_run",
            "{\"session_id\":\"" + sid + "\",\"from\":[0,64,0],\"axis\":\"x\","
                + "\"height\":4,\"material\":\"minecraft:stone_bricks\"}").code(), "missing to is rejected");
        assertEquals("schema", h.err("wall_run",
            "{\"session_id\":\"" + sid + "\",\"from\":[0,64,0],\"to\":[9,64,2],\"axis\":\"x\","
                + "\"height\":4,\"material\":\"minecraft:stone\"}").code(), "to off-axis rejected");
        assertEquals("schema", h.err("wall_run",
            "{\"session_id\":\"" + sid + "\",\"from\":[0,64,0],\"to\":[9,65,0],\"axis\":\"x\","
                + "\"height\":4,\"material\":\"minecraft:stone\"}").code(), "base y mismatch rejected");
        assertEquals("schema", h.err("wall_run",
            "{\"session_id\":\"" + sid + "\",\"from\":[0,64,0],\"to\":[9,64,0],\"axis\":\"x\","
                + "\"height\":4,\"material\":\"minecraft:stone\",\"openings\":["
                + "{\"offset\":8,\"width\":3,\"height\":1,\"type\":\"door\"}]}").code(), "opening past the end rejected");
        assertEquals("schema", h.err("wall_run",
            "{\"session_id\":\"" + sid + "\",\"from\":[0,64,0],\"to\":[9,64,0],\"axis\":\"x\","
                + "\"height\":4,\"material\":\"minecraft:stone\",\"openings\":["
                + "{\"offset\":0,\"width\":1,\"height\":4,\"type\":\"window\"}]}").code(), "window taller than the wall rejected");
        assertEquals("schema", h.err("wall_run",
            "{\"session_id\":\"" + sid + "\",\"from\":[0,64,0],\"to\":[9,64,0],\"axis\":\"x\","
                + "\"height\":4,\"material\":\"minecraft:stone\",\"openings\":["
                + "{\"offset\":0,\"width\":1,\"height\":5,\"type\":\"door\"}]}").code(), "door taller than the wall rejected");
        assertEquals(0, h.journal.depth(sid), "rejected sugar ops never enqueue");
    }

    @Test
    void floorSlabCompilesTopAtMinYThicknessDownward() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("f", 0);
        h.ok("floor_slab", "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[1,66,1],\"max\":[4,68,4]},"
            + "\"material\":\"minecraft:smooth_stone\",\"thickness\":3}");
        assertEquals(1, h.journal.depth(sid));
        JsonNode p = h.journal.queued(sid).get(0).payload();
        assertEquals("fill_box", h.journal.queued(sid).get(0).type());
        assertEquals(1, p.path("box").path("min").get(0).asInt());
        assertEquals(64, p.path("box").path("min").get(1).asInt(), "top layer at box.min.y, thickness downward");
        assertEquals(1, p.path("box").path("min").get(2).asInt());
        assertEquals(4, p.path("box").path("max").get(0).asInt());
        assertEquals(66, p.path("box").path("max").get(1).asInt());
        assertEquals(4, p.path("box").path("max").get(2).asInt());
        assertFalse(p.has("holes"));
        assertEquals("schema", h.err("floor_slab",
            "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[1,66,1],\"max\":[4,68,4]},"
                + "\"material\":\"minecraft:stone\",\"thickness\":17}").code(), "thickness 17 rejected");
        assertEquals("schema", h.err("floor_slab",
            "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[4,66,4],\"max\":[1,68,1]},"
                + "\"material\":\"minecraft:stone\"}").code(), "inverted box rejected");
        long depth = h.journal.depth(sid);
        assertEquals(1, depth);
    }

    @Test
    void fillBoxHolesAreValidatedAndCarried() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("h", 0);
        h.ok("fill_box", "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[0,64,0],\"max\":[3,64,3]},"
            + "\"block\":\"minecraft:stone\",\"holes\":[{\"min\":[1,64,1],\"max\":[2,64,2]}]}");
        assertEquals(1, h.journal.depth(sid));
        assertTrue(h.journal.queued(sid).get(0).payload().path("holes").isArray());
        assertEquals("schema", h.err("fill_box",
            "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[0,64,0],\"max\":[3,64,3]},"
                + "\"block\":\"minecraft:stone\",\"holes\":[{\"min\":[3,64,3],\"max\":[4,64,4]}]}").code(),
            "hole outside the fill box rejected");
        assertEquals("schema", h.err("fill_box",
            "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[0,64,0],\"max\":[3,64,3]},"
                + "\"block\":\"minecraft:stone\",\"holes\":[]}").code(), "empty holes array rejected");
        assertEquals("schema", h.err("fill_box",
            "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[0,64,0],\"max\":[3,64,3]},"
                + "\"block\":\"minecraft:stone\",\"holes\":[{\"min\":[2,64,2],\"max\":[1,64,1]}]}").code(),
            "inverted hole rejected");
    }

    @Test
    void sugarChunksClipHolesPerChunk() throws Exception {
        Harness h = new Harness(2, ToolRouter.DEFAULT_BULK_CALL_CAP);
        String sid = h.ok("session_start", "{\"name\":\"wbig\",\"origin\":[0,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":64,\"dy\":64,\"dz\":64}}").path("id").asText();
        JsonNode body = h.ok("wall_run", "{\"session_id\":\"" + sid + "\",\"from\":[0,64,0],\"to\":[63,64,0],"
            + "\"axis\":\"x\",\"height\":40,\"material\":\"minecraft:stone_bricks\",\"openings\":["
            + "{\"offset\":48,\"width\":6,\"height\":2,\"type\":\"window\"}]}");
        assertEquals(2, body.path("chunks").asInt(), "64x40 wall splits into 2 bounded chunks");
        List<OpJournal.JOp> ops = h.journal.queued(sid);
        assertEquals(2, ops.size());
        JsonNode firstHole = ops.get(0).payload().path("holes").get(0);
        JsonNode lastHole = ops.get(1).payload().path("holes").get(0);
        assertTrue(ops.get(0).payload().path("holes").isArray());
        assertTrue(ops.get(1).payload().path("holes").isArray());
        assertEquals(48, firstHole.path("min").get(0).asInt());
        assertEquals(50, firstHole.path("max").get(0).asInt(), "hole clipped to the first chunk");
        assertEquals(51, lastHole.path("min").get(0).asInt(), "hole clipped to the second chunk");
        assertEquals(53, lastHole.path("max").get(0).asInt());
        assertEquals(65, firstHole.path("min").get(1).asInt());
        assertEquals(66, lastHole.path("max").get(1).asInt());
        for (OpJournal.JOp op : ops) {
            assertEquals("fill_box", op.type());
            JsonNode b = op.payload().path("box");
            long vol = (long) (b.path("max").get(0).asInt() - b.path("min").get(0).asInt() + 1)
                * (b.path("max").get(1).asInt() - b.path("min").get(1).asInt() + 1)
                * (b.path("max").get(2).asInt() - b.path("min").get(2).asInt() + 1);
            assertTrue(vol <= ToolRouter.CHUNK_BLOCKS, "chunk volume " + vol);
        }
    }

    @Test
    void applyOpsAcceptsSugarAndHolesAndStopsAtBadHole() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.ok("session_start", "{\"name\":\"batch\",\"origin\":[0,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":16,\"dy\":8,\"dz\":16}}").path("id").asText();
        JsonNode body = h.ok("apply_ops", "{\"session_id\":\"" + sid + "\",\"ops\":["
            + "{\"op\":\"wall_run\",\"from\":[0,64,0],\"to\":[3,64,0],\"axis\":\"x\",\"height\":3,"
            + "\"material\":\"minecraft:stone_bricks\",\"openings\":[{\"offset\":1,\"width\":1,\"height\":2,\"type\":\"door\"}]},"
            + "{\"op\":\"fill_box\",\"box\":{\"min\":[0,64,4],\"max\":[3,64,7]},\"block\":\"minecraft:stone\","
            + "\"holes\":[{\"min\":[1,64,5],\"max\":[2,64,6]}]},"
            + "{\"op\":\"fill_box\",\"box\":{\"min\":[0,64,8],\"max\":[3,64,9]},\"block\":\"minecraft:stone\","
            + "\"holes\":[{\"min\":[9,64,9],\"max\":[10,64,10]}]},"
            + "{\"op\":\"set_block\",\"pos\":[1,64,1],\"block\":\"minecraft:dirt\"}]}");
        assertEquals(2, body.path("executed").asInt());
        assertEquals(2, body.path("error_index").asInt());
        assertEquals("schema", body.path("code").asText());
        assertEquals(1, body.path("remaining").asInt());
        List<OpJournal.JOp> ops = h.journal.queued(sid);
        assertEquals(2, ops.size());
        assertEquals("fill_box", ops.get(0).type());
        assertEquals("fill_box", ops.get(1).type());
        assertTrue(ops.get(0).payload().path("holes").isArray(), "wall sugar carries door holes");
        assertTrue(ops.get(1).payload().path("holes").isArray());
    }

    @Test
    void scanRegionPaletteHeightFlagsAndGuards() throws Exception {
        Harness h = new Harness(2, 100_000);
        h.wireDeep();
        String sid = h.start("scan", 0);
        h.put(0, 64, 0, "minecraft:stone");
        h.put(1, 64, 0, "minecraft:stone");
        h.put(0, 65, 0, "minecraft:glass");
        h.put(2, 64, 2, "minecraft:water");
        JsonNode scan = h.ok("scan_region", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[3,67,3]},\"detail\":\"both\"}");
        assertEquals("both", scan.path("detail").asText());
        assertEquals("minecraft:stone", scan.path("palette").get(0).path("id").asText());
        assertEquals(2, scan.path("palette").get(0).path("count").asInt());
        assertEquals(64, scan.path("min_y").asInt());
        assertEquals(65, scan.path("max_y").asInt());
        assertTrue(scan.path("water").asBoolean());
        assertFalse(scan.path("lava").asBoolean());
        JsonNode paletteOnly = h.ok("scan_region", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[3,67,3]},\"detail\":\"palette\"}");
        assertFalse(paletteOnly.has("min_y"));
        assertEquals("schema", h.err("scan_region", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[3,67,3]},\"detail\":\"nope\"}").code());
        assertEquals("out_of_extent", h.err("scan_region", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[99,67,3]}}").code());
        JsonNode s2 = h.ok("session_start", "{\"name\":\"caps\",\"origin\":[32,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":8,\"dy\":4,\"dz\":8}}");
        assertTrue(s2.path("capabilities").path("read_deep").asBoolean());
    }

    @Test
    void scanLightAggregatesAndEnforcesGuards() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("light", 0);
        JsonNode s = h.ok("session_start", "{\"name\":\"lightcaps\",\"origin\":[32,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":8,\"dy\":4,\"dz\":8}}");
        assertFalse(s.path("capabilities").path("read_light").asBoolean());
        assertEquals("light_unsupported", h.err("scan_light", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[1,64,1]}}").code());
        DeepRead.LightSource src = (x, y, z) -> new DeepRead.LightSample(x == 0 ? 2 : 12, x == 0 ? 1 : 4, 0);
        h.router.setLightReader((minX, minY, minZ, maxX, maxY, maxZ, threshold) ->
            DeepRead.light(src, minX, minY, minZ, maxX, maxY, maxZ, threshold));
        JsonNode caps = h.ok("session_start", "{\"name\":\"lightcaps2\",\"origin\":[48,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":8,\"dy\":4,\"dz\":8}}");
        assertTrue(caps.path("capabilities").path("read_light").asBoolean());
        JsonNode out = h.ok("scan_light", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[1,64,0]},\"threshold\":8}");
        assertEquals(2, out.path("cells").asInt());
        assertEquals(8, out.path("threshold").asInt());
        assertEquals(1, out.path("dark_total").asInt());
        assertEquals(7.0, out.path("effective").path("avg").asDouble());
        assertEquals("schema", h.err("scan_light", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[1,64,0]},\"threshold\":16}").code());
        assertEquals("out_of_extent", h.err("scan_light", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[99,64,0]}}").code());
        JsonNode def = h.ok("scan_light", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[1,64,0]}}");
        assertEquals(8, def.path("threshold").asInt());
    }

    @Test
    void getBlockReturnsIdStatesAndAir() throws Exception {
        Harness h = new Harness(2, 100_000);
        h.wireDeep();
        String sid = h.start("get", 0);
        h.put(1, 64, 1, "minecraft:oak_stairs[facing=east,half=top]");
        JsonNode one = h.ok("get_block", "{\"session_id\":\"" + sid + "\",\"pos\":[1,64,1]}");
        assertEquals("minecraft:oak_stairs", one.path("block").path("id").asText());
        assertEquals("east", one.path("block").path("states").path("facing").asText());
        assertEquals("top", one.path("block").path("states").path("half").asText());
        JsonNode air = h.ok("get_block", "{\"session_id\":\"" + sid + "\",\"pos\":[2,64,2]}");
        assertTrue(air.path("block").isNull());
        assertEquals("out_of_extent", h.err("get_block", "{\"session_id\":\"" + sid + "\",\"pos\":[99,64,1]}").code());
        assertEquals("schema", h.err("get_block", "{\"session_id\":\"" + sid + "\",\"pos\":[1,64]}").code());
    }

    @Test
    void editBlockStatesMergesPatchPreservesIdAndJournalsOneOp() throws Exception {
        Harness h = new Harness(8, 100_000);
        h.wireStates();
        String sid = h.start("states", 0);
        h.put(1, 64, 1, "minecraft:oak_stairs[facing=east,half=top]");
        JsonNode r = h.ok("edit_block_states", "{\"session_id\":\"" + sid + "\",\"pos\":[1,64,1],"
            + "\"states\":{\"facing\":\"south\"},\"merge\":true}");
        assertEquals("minecraft:oak_stairs", r.path("block").asText());
        assertEquals("minecraft:oak_stairs", r.path("before").path("id").asText());
        assertEquals("east", r.path("before").path("states").path("facing").asText());
        assertEquals("top", r.path("before").path("states").path("half").asText());
        assertEquals("south", r.path("after").path("states").path("facing").asText());
        assertEquals("top", r.path("after").path("states").path("half").asText(), "untouched keys survive the merge");
        assertEquals("facing", r.path("changed").get(0).asText());
        long seq = r.path("seq").asLong();
        assertEquals(1, h.journal.all(sid).size(), "one journaled set_block op");
        OpJournal.JOp op = h.journal.get(sid, seq);
        assertEquals("set_block", op.type());
        assertEquals("minecraft:oak_stairs", op.payload().path("block").asText(), "block id is preserved");
        assertEquals("south", op.payload().path("states").path("facing").asText());
        assertEquals("top", op.payload().path("states").path("half").asText());
        assertEquals("1,64,1", op.payload().path("pos").get(0).asText() + ","
            + op.payload().path("pos").get(1).asText() + "," + op.payload().path("pos").get(2).asText());
    }

    @Test
    void editBlockStatesRejectsInvalidPropertyValueAirAndDenied() throws Exception {
        Harness h = new Harness(8, 100_000);
        h.wireStates();
        String sid = h.start("bad", 0);
        h.put(1, 64, 1, "minecraft:oak_stairs[facing=east,half=top]");
        ToolRouter.Result prop = h.err("edit_block_states", "{\"session_id\":\"" + sid + "\",\"pos\":[1,64,1],"
            + "\"states\":{\"color\":\"red\"}}");
        assertEquals("state_invalid", prop.code());
        assertTrue(prop.error().contains("block=minecraft:oak_stairs"));
        assertTrue(prop.error().contains("property=color"));
        ToolRouter.Result value = h.err("edit_block_states", "{\"session_id\":\"" + sid + "\",\"pos\":[1,64,1],"
            + "\"states\":{\"facing\":\"sideways\"}}");
        assertEquals("state_invalid", value.code());
        assertTrue(value.error().contains("value=sideways"));
        assertEquals(0, h.journal.all(sid).size(), "rejected patches journal nothing");
        ToolRouter.Result air = h.err("edit_block_states", "{\"session_id\":\"" + sid + "\",\"pos\":[2,64,2],"
            + "\"states\":{\"facing\":\"south\"}}");
        assertEquals("not_editable", air.code());
        h.put(3, 64, 3, "minecraft:bedrock");
        ToolRouter.Result denied = h.err("edit_block_states", "{\"session_id\":\"" + sid + "\",\"pos\":[3,64,3],"
            + "\"states\":{\"facing\":\"south\"}}");
        assertEquals("not_editable", denied.code());
        assertTrue(denied.error().contains("denied-blocks"));
    }

    @Test
    void editBlockStatesEnforcesLimitsUnsupportedMergeAndAccessGate() throws Exception {
        Harness h = new Harness(8, 100_000);
        String sid = h.start("limits", 0);
        h.put(1, 64, 1, "minecraft:oak_stairs[facing=east]");
        assertEquals("state_unsupported", h.err("edit_block_states", "{\"session_id\":\"" + sid + "\","
            + "\"pos\":[1,64,1],\"states\":{\"facing\":\"south\"}}").code(), "no provider -> unsupported");
        assertEquals("state_unsupported", h.err("list_block_states", "{\"block\":\"minecraft:oak_stairs\"}").code());
        h.wireStates();
        assertEquals("schema", h.err("edit_block_states", "{\"session_id\":\"" + sid + "\",\"pos\":[1,64,1],"
            + "\"states\":{\"facing\":\"south\"},\"merge\":false}").code());
        assertEquals("schema", h.err("edit_block_states", "{\"session_id\":\"" + sid + "\",\"pos\":[1,64,1],"
            + "\"states\":{}}").code());
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 33; i++) {
            if (i > 0) big.append(',');
            big.append("\"p").append(i).append("\":\"v\"");
        }
        assertEquals("schema", h.err("edit_block_states", "{\"session_id\":\"" + sid + "\",\"pos\":[1,64,1],"
            + "\"states\":{" + big + "}}").code());
        String longValue = "x".repeat(65);
        assertEquals("schema", h.err("edit_block_states", "{\"session_id\":\"" + sid + "\",\"pos\":[1,64,1],"
            + "\"states\":{\"facing\":\"" + longValue + "\"}}").code());
        h.router.setAccessMode(mcai.core.AccessMode.ASK_EVERY_TIME);
        assertEquals("needs_plan", h.err("edit_block_states", "{\"session_id\":\"" + sid + "\",\"pos\":[1,64,1],"
            + "\"states\":{\"facing\":\"south\"}}").code());
    }

    @Test
    void listBlockStatesReturnsBoundedCatalogAndUnknownBlock() throws Exception {
        Harness h = new Harness(2, 100_000);
        h.wireStates();
        JsonNode cat = h.ok("list_block_states", "{\"block\":\"minecraft:oak_stairs\"}");
        assertEquals("minecraft:oak_stairs", cat.path("block").asText());
        assertEquals(64, cat.path("value_limit").asInt());
        assertEquals(4, cat.path("properties").size());
        assertEquals("facing", cat.path("properties").get(0).path("name").asText(), "properties sorted");
        assertEquals(4, cat.path("properties").get(0).path("values").size());
        assertEquals("unknown_block", h.err("list_block_states", "{\"block\":\"minecraft:not_a_block\"}").code());
        assertEquals("schema", h.err("list_block_states", "{}").code());
    }

    @Test
    void stateCapabilitiesFollowTheProviderWiring() throws Exception {
        Harness h = new Harness(2, 100_000);
        JsonNode off = h.ok("session_start", "{\"name\":\"off\",\"origin\":[0,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":8,\"dy\":4,\"dz\":8}}");
        assertFalse(off.path("capabilities").path("state_edit").asBoolean());
        assertFalse(off.path("capabilities").path("state_enum").asBoolean());
        h.wireStates();
        JsonNode on = h.ok("session_start", "{\"name\":\"on\",\"origin\":[16,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":8,\"dy\":4,\"dz\":8}}");
        assertTrue(on.path("capabilities").path("state_edit").asBoolean());
        assertTrue(on.path("capabilities").path("state_enum").asBoolean());
    }

    @Test
    void verifyPlanPassFailTruncationAndGuards() throws Exception {
        Harness h = new Harness(2, 100_000);
        h.wireDeep();
        String sid = h.start("verify", 0);
        for (int x = 0; x <= 1; x++) for (int z = 0; z <= 1; z++) h.put(x, 64, z, "minecraft:stone");
        String ops = "{\"session_id\":\"" + sid + "\",\"expected\":{\"ops\":["
            + "{\"op\":\"fill_box\",\"box\":{\"min\":[0,64,0],\"max\":[1,64,1]},\"block\":\"minecraft:stone\"}]}}";
        JsonNode pass = h.ok("verify_plan", ops);
        assertTrue(pass.path("pass").asBoolean());
        assertEquals(4, pass.path("checked").asInt());
        h.put(1, 64, 1, "minecraft:dirt");
        JsonNode fail = h.ok("verify_plan", ops);
        assertFalse(fail.path("pass").asBoolean());
        assertEquals(1, fail.path("mismatches").size());
        assertEquals("minecraft:stone", fail.path("mismatches").get(0).path("expected").asText());
        assertEquals("minecraft:dirt", fail.path("mismatches").get(0).path("actual").asText());
        h.blocks.clear();
        for (int i = 0; i < 12; i++) h.put(i % 6, 64 + (i / 6), 3, "minecraft:dirt");
        StringBuilder cells = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            if (i > 0) cells.append(',');
            cells.append("{\"pos\":[").append(i % 6).append(',').append(64 + (i / 6)).append(",3],\"block\":\"minecraft:stone\"}");
        }
        JsonNode many = h.ok("verify_plan", "{\"session_id\":\"" + sid + "\",\"expected\":{\"cells\":[" + cells + "]}}");
        assertFalse(many.path("pass").asBoolean());
        assertEquals(10, many.path("mismatches").size());
        assertTrue(many.path("truncated").asBoolean());
        assertEquals(12, many.path("mismatched_total").asInt());
        JsonNode filtered = h.ok("verify_plan", "{\"session_id\":\"" + sid + "\",\"expected\":{\"cells\":["
            + "{\"pos\":[0,64,3],\"block\":\"minecraft:dirt\"},{\"pos\":[5,65,3],\"block\":\"minecraft:dirt\"}]},"
            + "\"box\":{\"min\":[0,64,3],\"max\":[0,64,3]}}");
        assertEquals(1, filtered.path("checked").asInt());
        assertEquals(1, filtered.path("skipped_outside_box").asInt());
        assertEquals("schema", h.err("verify_plan", "{\"session_id\":\"" + sid + "\",\"expected\":{\"ops\":["
            + "{\"op\":\"clone_region\",\"src\":{\"min\":[0,64,0],\"max\":[1,64,1]},\"dst\":[2,64,2]}]}}").code());
        assertEquals("out_of_extent", h.err("verify_plan", "{\"session_id\":\"" + sid + "\",\"expected\":{\"cells\":["
            + "{\"pos\":[90,64,0],\"block\":\"minecraft:stone\"}]}}").code(), "cells outside extent are rejected");
    }

    @Test
    void verifyPlanWithoutDeepReaderIsUnsupported() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("nodeep", 0);
        assertEquals("adapter_unsupported", h.err("verify_plan", "{\"session_id\":\"" + sid + "\",\"expected\":{\"cells\":["
            + "{\"pos\":[0,64,0],\"block\":\"minecraft:stone\"}]}}").code());
        assertEquals("adapter_unsupported", h.err("get_block", "{\"session_id\":\"" + sid + "\",\"pos\":[0,64,0]}").code());
        assertEquals("adapter_unsupported", h.err("find_blocks", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[3,67,3]},\"blocks\":[\"minecraft:stone\"]}").code());
        assertEquals("adapter_unsupported", h.err("get_entities", "{\"session_id\":\"" + sid + "\"}").code());
        assertEquals("adapter_unsupported", h.err("get_biome", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[3,67,3]}}").code());
    }

    @Test
    void findBlocksPositionsTotalsAndGuards() throws Exception {
        Harness h = new Harness(2, 100_000);
        h.wireDeep();
        String sid = h.start("find", 0);
        h.put(0, 64, 0, "minecraft:stone");
        h.put(1, 64, 0, "minecraft:stone");
        h.put(0, 65, 0, "minecraft:stone_bricks[facing=east]");
        JsonNode find = h.ok("find_blocks", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[3,67,3]},"
            + "\"blocks\":[\"minecraft:stone\",\"minecraft:stone_bricks\"]}");
        assertEquals(3, find.path("total").asInt());
        assertEquals(3, find.path("positions").size());
        assertFalse(find.path("truncated").asBoolean());
        assertEquals("minecraft:stone", find.path("positions").get(0).path("id").asText());
        assertEquals(0, find.path("positions").get(0).path("pos").get(0).asInt());
        assertEquals("minecraft:stone_bricks", find.path("positions").get(1).path("id").asText(),
            "x-major walk: (0,65,0) bricks before (1,64,0) stone");
        assertEquals("schema", h.err("find_blocks", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[3,67,3]},\"blocks\":[]}").code());
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 17; i++) {
            if (i > 0) many.append(',');
            many.append("\"minecraft:stone\"");
        }
        assertEquals("schema", h.err("find_blocks", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[3,67,3]},\"blocks\":[" + many + "]}").code());
        assertEquals("out_of_extent", h.err("find_blocks", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[90,64,0],\"max\":[91,67,1]},\"blocks\":[\"minecraft:stone\"]}").code());
    }

    @Test
    void findBlocksCapsPositionsAt256() throws Exception {
        Harness h = new Harness(2, 100_000);
        h.wireDeep();
        String sid = h.ok("session_start", "{\"name\":\"cap\",\"origin\":[0,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":8,\"dy\":8,\"dz\":8}}").path("id").asText();
        for (int i = 0; i < 300; i++) h.put(i % 8, 64 + i / 64, (i / 8) % 8, "minecraft:dirt");
        JsonNode capped = h.ok("find_blocks", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[7,71,7]},\"blocks\":[\"minecraft:dirt\"]}");
        assertEquals(300, capped.path("total").asInt());
        assertEquals(256, capped.path("positions").size());
        assertTrue(capped.path("truncated").asBoolean());
    }

    @Test
    void getEntitiesFiltersBoxAndDefaultsToExtent() throws Exception {
        Harness h = new Harness(2, 100_000);
        h.wireDeep();
        String sid = h.start("ents", 0);
        h.entityRows.add(new DeepRead.EntityRow("minecraft:cow", "u-1", 1, 64, 1));
        h.entityRows.add(new DeepRead.EntityRow("minecraft:armor_stand", "u-2", 2, 64, 2));
        h.entityRows.add(new DeepRead.EntityRow("minecraft:pig", "u-3", 50, 64, 50));
        JsonNode all = h.ok("get_entities", "{\"session_id\":\"" + sid + "\"}");
        assertEquals(2, all.path("total").asInt(), "entities outside the session extent are excluded");
        assertEquals(2, all.path("entities").size());
        assertEquals("minecraft:cow", all.path("entities").get(0).path("type").asText());
        assertEquals("u-1", all.path("entities").get(0).path("uuid").asText());
        assertEquals(1, all.path("entities").get(0).path("pos").get(0).asInt());
        JsonNode boxed = h.ok("get_entities", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[1,64,1],\"max\":[1,64,1]}}");
        assertEquals(1, boxed.path("total").asInt());
        assertEquals("minecraft:cow", boxed.path("entities").get(0).path("type").asText());
        assertEquals("out_of_extent", h.err("get_entities", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[99,64,0],\"max\":[99,64,0]}}").code());
    }

    @Test
    void getBiomeDominantAndTopCounts() throws Exception {
        Harness h = new Harness(2, 100_000);
        h.wireDeep();
        String sid = h.start("biome", 0);
        for (int x = 0; x < 8; x++) {
            for (int z = 0; z < 8; z++) {
                h.biomeAt.put(x + "," + z, (x * 8 + z) < 40 ? "minecraft:river" : "minecraft:plains");
            }
        }
        JsonNode biome = h.ok("get_biome", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[0,64,0],\"max\":[7,67,7]}}");
        assertEquals("minecraft:river", biome.path("biome").asText());
        assertEquals(2, biome.path("counts").size());
        assertEquals("minecraft:river", biome.path("counts").get(0).path("id").asText());
        assertEquals(40, biome.path("counts").get(0).path("count").asInt());
        assertEquals("minecraft:plains", biome.path("counts").get(1).path("id").asText());
        assertEquals(24, biome.path("counts").get(1).path("count").asInt());
        assertEquals(64, biome.path("sampled").asInt());
        assertEquals("schema", h.err("get_biome", "{\"session_id\":\"" + sid + "\"}").code());
        assertEquals("out_of_extent", h.err("get_biome", "{\"session_id\":\"" + sid + "\","
            + "\"box\":{\"min\":[90,64,0],\"max\":[91,67,1]}}").code());
        JsonNode caps = h.ok("session_start", "{\"name\":\"mapcaps\",\"origin\":[32,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":4,\"dy\":4,\"dz\":4}}");
        assertTrue(caps.path("capabilities").path("read_map").asBoolean());
        assertTrue(caps.path("capabilities").path("read_entities").asBoolean());
    }

    @Test
    void sessionEndDispatchesSessionEndOpAndAdvertisesCaps() throws Exception {
        Harness h = new Harness(2, 100_000);
        String sid = h.start("a", 0);
        h.router.setCapabilities(true, true);
        JsonNode s2 = h.ok("session_start", "{\"name\":\"b\",\"origin\":[32,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":8,\"dy\":4,\"dz\":8}}");
        assertTrue(s2.path("capabilities").path("entity_decor").asBoolean());
        assertTrue(s2.path("capabilities").path("block_states").asBoolean());
        h.ok("spawn_armor_stand", "{\"session_id\":\"" + sid + "\",\"pos\":[1,64,1]}");
        h.ok("session_end", "{\"session_id\":\"" + sid + "\",\"keep_blocks\":false}");
        h.router.drain(sid);
        assertEquals(1, h.applied.get(), "canceled spawn op + one session_end op");
        assertEquals(0, h.journal.depth(sid));
    }

    private record CountingActions(AtomicInteger teleports, AtomicInteger gives, List<Long> times,
                                   List<String> weathers, List<String> sounds,
                                   String failPlayer) implements Providers.Actions {
        static CountingActions fresh() {
            return new CountingActions(new AtomicInteger(), new AtomicInteger(), new ArrayList<>(),
                new ArrayList<>(), new ArrayList<>(), null);
        }

        @Override
        public void teleport(String player, double x, double y, double z) {
            if (player.equals(failPlayer)) throw new ActionError("unknown_player", "player not online: " + player);
            teleports.incrementAndGet();
        }

        @Override
        public int give(String player, String item, int count) {
            gives.incrementAndGet();
            return count;
        }

        @Override
        public void message(String player, String message) { }

        @Override
        public void time(long ticks) {
            times.add(ticks);
        }

        @Override
        public void weather(String weather, Integer durationSeconds) {
            weathers.add(weather + (durationSeconds == null ? "" : "/" + durationSeconds));
        }

        @Override
        public void sound(String sound, String player, double[] pos) {
            sounds.add(sound + (player == null ? "@" + pos[0] + "," + pos[1] + "," + pos[2] : "@" + player));
        }
    }

    @Test
    void actionsAreGatedOffByDefaultAndAudited() throws Exception {
        Harness h = new Harness(512, ToolRouter.DEFAULT_BULK_CALL_CAP);
        CountingActions fake = CountingActions.fresh();
        List<String> audit = new ArrayList<>();
        h.router.setActions(fake, false);
        h.router.setActionAudit(audit::add);

        ToolRouter.Result off = h.err("teleport_player", "{\"player\":\"Steve\",\"pos\":[0,64,0]}");
        assertFalse(off.ok());
        assertEquals("actions_disabled", off.code());
        assertTrue(off.error().contains("enable-actions=true"));
        assertEquals(0, fake.teleports().get());
        assertEquals(1, audit.size());
        assertTrue(audit.get(0).contains("who=internal tool=teleport_player"));
        assertTrue(audit.get(0).contains("result=error(actions_disabled)"));

        JsonNode capsOff = h.ok("session_start", "{\"name\":\"gated\",\"origin\":[0,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":4,\"dy\":4,\"dz\":4}}");
        assertFalse(capsOff.path("capabilities").path("actions").asBoolean());

        h.router.setActions(fake, true);
        JsonNode ok = h.ok("teleport_player", "{\"player\":\"Steve\",\"pos\":[0,64,0]}");
        assertTrue(ok.path("ok").asBoolean());
        assertEquals("teleport_player", ok.path("tool").asText());
        assertEquals(1, fake.teleports().get());
        assertTrue(audit.get(1).startsWith("action audit: who=internal tool=teleport_player args=player=Steve pos=0,64,0"));
        assertTrue(audit.get(1).contains("result=ok"));
        assertTrue(audit.get(1).matches(".*dur=\\d+ms$"));

        JsonNode capsOn = h.ok("session_start", "{\"name\":\"enabled\",\"origin\":[16,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":4,\"dy\":4,\"dz\":4}}");
        assertTrue(capsOn.path("capabilities").path("actions").asBoolean());
    }

    @Test
    void actionValidationResolvesTimeAndMapsAdapterErrors() throws Exception {
        Harness h = new Harness(512, ToolRouter.DEFAULT_BULK_CALL_CAP);
        CountingActions fake = CountingActions.fresh();
        h.router.setActions(fake, true);

        assertEquals("schema", h.err("give_item",
            "{\"player\":\"Steve\",\"item\":\"minecraft:diamond\",\"count\":65}").code());
        assertEquals("schema", h.err("set_time", "{\"time\":24001}").code());
        assertEquals("schema", h.err("send_message", "{\"player\":\"Steve\",\"message\":\"\"}").code());
        assertEquals("schema", h.err("play_sound", "{\"sound\":\"minecraft:ui.button.click\"}").code());
        assertEquals("schema", h.err("play_sound",
            "{\"sound\":\"minecraft:ui.button.click\",\"player\":\"Steve\",\"pos\":[0,64,0]}").code());

        JsonNode give = h.ok("give_item", "{\"player\":\"Steve\",\"item\":\"minecraft:diamond\",\"count\":8}");
        assertEquals(8, give.path("count").asInt());
        JsonNode time = h.ok("set_time", "{\"time\":\"noon\"}");
        assertEquals(6000, time.path("time").asLong());
        h.ok("set_weather", "{\"weather\":\"thunder\",\"duration_s\":120}");
        h.ok("play_sound", "{\"sound\":\"minecraft:block.note_block.harp\",\"pos\":[1,70,2]}");
        assertEquals(List.of(6000L), fake.times());
        assertEquals(List.of("thunder/120"), fake.weathers());
        assertEquals(List.of("minecraft:block.note_block.harp@1.0,70.0,2.0"), fake.sounds());

        CountingActions failing = new CountingActions(fake.teleports(), fake.gives(), fake.times(),
            fake.weathers(), fake.sounds(), "Ghost");
        h.router.setActions(failing, true);
        ToolRouter.Result err = h.err("teleport_player", "{\"player\":\"Ghost\",\"pos\":[0,64,0]}");
        assertEquals("unknown_player", err.code());
        assertTrue(err.error().contains("not online"));
    }

    @Test
    void deniedBlocksRejectWorldOpsBeforeEnqueue() throws Exception {
        Harness h = new Harness(512, ToolRouter.DEFAULT_BULK_CALL_CAP); // router default = 3 blocked ids
        String sid = h.start("deny", 0);

        ToolRouter.Result sb = h.err("set_block",
            "{\"session_id\":\"" + sid + "\",\"pos\":[0,64,0],\"block\":\"minecraft:command_block\"}");
        assertFalse(sb.ok());
        assertEquals("denied_block", sb.code());
        assertTrue(sb.error().contains("minecraft:command_block"));

        assertEquals("denied_block", h.err("fill_box",
            "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[0,64,0],\"max\":[1,64,1]},"
                + "\"block\":\"minecraft:barrier\"}").code());
        assertEquals("denied_block", h.err("replace_blocks",
            "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[0,64,0],\"max\":[1,64,0]},"
                + "\"from\":\"minecraft:stone\",\"to\":\"minecraft:bedrock\"}").code());
        assertEquals("denied_block", h.err("wall_run",
            "{\"session_id\":\"" + sid + "\",\"from\":[0,64,0],\"to\":[3,64,0],\"axis\":\"x\",\"height\":3,"
                + "\"material\":\"minecraft:bedrock\"}").code());

        h.ok("set_block", "{\"session_id\":\"" + sid + "\",\"pos\":[2,64,2],\"block\":\"minecraft:stone\"}");

        h.router.setDeniedBlocks(Set.of("minecraft:sponge"));
        assertTrue(h.err("set_block",
            "{\"session_id\":\"" + sid + "\",\"pos\":[3,64,3],\"block\":\"minecraft:command_block\"}").ok(),
            "a custom list replaces the defaults");
        assertEquals("denied_block", h.err("set_block",
            "{\"session_id\":\"" + sid + "\",\"pos\":[4,64,4],\"block\":\"minecraft:sponge\"}").code());
    }

    @Test
    void applyOpsStopsAtTheFirstDeniedBlock() throws Exception {
        Harness h = new Harness(512, ToolRouter.DEFAULT_BULK_CALL_CAP);
        String sid = h.start("deny-batch", 0);
        JsonNode out = h.ok("apply_ops", "{\"session_id\":\"" + sid + "\",\"ops\":["
            + "{\"op\":\"set_block\",\"pos\":[0,64,0],\"block\":\"minecraft:stone\"},"
            + "{\"op\":\"set_block\",\"pos\":[1,64,0],\"block\":\"minecraft:command_block\"},"
            + "{\"op\":\"set_block\",\"pos\":[2,64,0],\"block\":\"minecraft:dirt\"}]}");
        assertEquals(1, out.path("executed").asInt());
        assertEquals(1, out.path("error_index").asInt());
        assertEquals("denied_block", out.path("code").asText());
        assertEquals(1, out.path("remaining").asInt());
    }

    @Test
    void accessModeDefaultsToFullAccessSoDirectCallsWork() throws Exception {
        Harness h = new Harness(512, ToolRouter.DEFAULT_BULK_CALL_CAP);
        assertEquals(mcai.core.AccessMode.FULL_ACCESS, h.router.getAccessMode());
        String sid = h.start("access-default", 0);
        h.ok("set_block", "{\"session_id\":\"" + sid + "\",\"pos\":[0,64,0],\"block\":\"minecraft:stone\"}");
        h.ok("fill_box", "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[0,64,1],\"max\":[1,64,1]},"
            + "\"block\":\"minecraft:stone\"}");
        h.router.drain(sid);
        assertEquals(2, h.applied.get());
    }

    @Test
    void nonFullAccessModesReturnNeedsPlanForMutatingTools() throws Exception {
        Harness h = new Harness(512, ToolRouter.DEFAULT_BULK_CALL_CAP);
        String sid = h.start("access-gate", 0);
        h.router.setAccessMode(mcai.core.AccessMode.ASK_EVERY_TIME);

        for (String[] call : new String[][] {
            {"set_block", "{\"session_id\":\"" + sid + "\",\"pos\":[0,64,0],\"block\":\"minecraft:stone\"}"},
            {"fill_box", "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[0,64,0],\"max\":[1,64,1]},\"block\":\"minecraft:stone\"}"},
            {"wall_run", "{\"session_id\":\"" + sid + "\",\"from\":[0,64,0],\"to\":[3,64,0],\"axis\":\"x\",\"height\":3,\"material\":\"minecraft:stone\"}"},
            {"apply_ops", "{\"session_id\":\"" + sid + "\",\"ops\":[{\"op\":\"set_block\",\"pos\":[0,64,0],\"block\":\"minecraft:stone\"}]}"},
            {"spawn_armor_stand", "{\"session_id\":\"" + sid + "\",\"pos\":[0,64,0]}"},
            {"summon_mob", "{\"session_id\":\"" + sid + "\",\"type\":\"minecraft:pig\",\"pos\":[0,64,0]}"},
            {"teleport_player", "{\"player\":\"Alice\",\"pos\":[0,64,0]}"},
            {"save_template", "{\"session_id\":\"" + sid + "\",\"name\":\"hut\",\"region\":{\"min\":[0,64,0],\"max\":[2,66,2]}}"},
            {"compose_zone", "{\"session_id\":\"" + sid + "\",\"placements\":[{\"template\":\"hut-8x8\",\"anchor\":[0,64,0]}]}"},
        }) {
            ToolRouter.Result r = h.err(call[0], call[1]);
            assertFalse(r.ok(), call[0] + " must be gated");
            assertEquals("needs_plan", r.code(), call[0]);
            assertTrue(r.error().contains("askeverytime"), call[0]);
        }
        assertEquals(0, h.applied.get(), "gated calls must not execute");
        assertEquals(0, h.journal.depth(sid));

        assertTrue(h.err("plan_layout", "{\"origin\":[0,64,0],\"footprint\":{\"dx\":8,\"dz\":8},\"floors\":2,"
            + "\"floor_height\":4,\"materials\":{\"wall\":\"minecraft:stone\",\"floor\":\"minecraft:oak_planks\"},"
            + "\"corridor_width\":2,\"room\":{\"dx\":3,\"dz\":3}}").ok(),
            "dry-run plan_layout stays read-only");
        assertEquals("needs_plan", h.err("plan_layout", "{\"origin\":[0,64,0],\"footprint\":{\"dx\":8,\"dz\":8},"
            + "\"floors\":2,\"floor_height\":4,\"materials\":{\"wall\":\"minecraft:stone\",\"floor\":\"minecraft:oak_planks\"},"
            + "\"corridor_width\":2,\"room\":{\"dx\":3,\"dz\":3},\"apply\":true,\"session_id\":\"" + sid + "\"}").code(),
            "apply=true is a direct mutation and needs a plan");

        h.router.setAccessMode(mcai.core.AccessMode.AUTO_APPROVE);
        assertEquals("needs_plan", h.err("set_block",
            "{\"session_id\":\"" + sid + "\",\"pos\":[1,64,1],\"block\":\"minecraft:stone\"}").code());

        h.router.setAccessMode(mcai.core.AccessMode.FULL_ACCESS);
        h.ok("set_block", "{\"session_id\":\"" + sid + "\",\"pos\":[2,64,2],\"block\":\"minecraft:stone\"}");
        h.router.drain(sid);
        assertEquals(1, h.applied.get(), "switching back to fullaccess restores direct calls");
    }

    // ---- v0.15.0 NBT read/write (T-101) ----

    /** In-memory NBT provider: records calls, denies the fixed floor, echoes policy-free results. */
    private static final class FakeNbt implements Providers.Nbt {
        final List<String> reads = new ArrayList<>();
        final List<String> writes = new ArrayList<>();

        @Override
        public ObjectNode read(mcai.core.control.NbtOps.Target target, String path, SessionRegistry.Session session) {
            reads.add((target.uuid() != null ? "uuid:" + target.uuid() : "pos:" + target.x() + "," + target.y() + "," + target.z())
                + (path.isEmpty() ? "" : "#" + path));
            ObjectNode out = MAPPER.createObjectNode();
            out.put("target", target.kind());
            out.put("format", "snbt");
            out.put("nbt", "{CustomName:\"Cow\"}");
            out.put("bytes", 19);
            return out;
        }

        @Override
        public ObjectNode write(mcai.core.control.NbtOps.Target target, String snbt, boolean merge,
                                SessionRegistry.Session session) {
            if (target.blockEntity()) {
                String blockId = (target.x() == 7 && target.z() == 7) ? "minecraft:structure_block" : "minecraft:chest";
                if (mcai.core.control.NbtOps.deniedBlockEntity(blockId, DeniedBlocks.DEFAULT)) {
                    throw new mcai.core.control.NbtOps.NbtError("denied_nbt", "block entity " + blockId + " is denied");
                }
            }
            writes.add((merge ? "merge:" : "replace:") + snbt);            ObjectNode out = MAPPER.createObjectNode();
            out.put("merge", merge);
            return out;
        }
    }

    @Test
    void nbtCapabilitiesFollowTheProvider() throws Exception {
        Harness h = new Harness(512, ToolRouter.DEFAULT_BULK_CALL_CAP);
        JsonNode capsOff = h.ok("session_start", "{\"name\":\"nbt-off\",\"origin\":[0,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":4,\"dy\":4,\"dz\":4}}");
        assertFalse(capsOff.path("capabilities").path("nbt_read").asBoolean());
        assertFalse(capsOff.path("capabilities").path("nbt_write").asBoolean());

        h.router.setNbt(new FakeNbt());
        JsonNode capsOn = h.ok("session_start", "{\"name\":\"nbt-on\",\"origin\":[16,64,0],\"rotation\":0,"
            + "\"extent\":{\"dx\":4,\"dy\":4,\"dz\":4}}");
        assertTrue(capsOn.path("capabilities").path("nbt_read").asBoolean());
        assertTrue(capsOn.path("capabilities").path("nbt_write").asBoolean());
    }

    @Test
    void nbtToolsReturnUnsupportedWithoutAProvider() throws Exception {
        Harness h = new Harness(512, ToolRouter.DEFAULT_BULK_CALL_CAP);
        String sid = h.start("nbt-none", 0);
        assertEquals("nbt_unsupported", h.err("get_nbt", "{\"session_id\":\"" + sid
            + "\",\"target\":\"entity\",\"pos\":[0,64,0]}").code());
        assertEquals("nbt_unsupported", h.err("set_nbt", "{\"session_id\":\"" + sid
            + "\",\"target\":\"entity\",\"pos\":[0,64,0],\"nbt\":\"{CustomName:\\\"Cow\\\"}\"}").code());
    }

    @Test
    void getNbtReadsInsideTheExtentAndRejectsOutside() throws Exception {
        Harness h = new Harness(512, ToolRouter.DEFAULT_BULK_CALL_CAP);
        FakeNbt fake = new FakeNbt();
        h.router.setNbt(fake);
        String sid = h.start("nbt-read", 0);

        JsonNode out = h.ok("get_nbt", "{\"session_id\":\"" + sid + "\",\"target\":\"entity\",\"pos\":[1,65,1],"
            + "\"path\":\"Attributes\"}");
        assertEquals("entity", out.path("target").asText());
        assertEquals("{CustomName:\"Cow\"}", out.path("nbt").asText());
        assertEquals(List.of("pos:1,65,1#Attributes"), fake.reads);

        assertEquals("out_of_extent", h.err("get_nbt", "{\"session_id\":\"" + sid
            + "\",\"target\":\"block_entity\",\"pos\":[40,64,40]}").code());
        assertEquals("schema", h.err("get_nbt", "{\"session_id\":\"" + sid
            + "\",\"target\":\"block_entity\"}").code());

        JsonNode byUuid = h.ok("get_nbt", "{\"session_id\":\"" + sid
            + "\",\"target\":\"entity\",\"uuid\":\"" + java.util.UUID.randomUUID() + "\"}");
        assertTrue(byUuid.path("bytes").asInt() > 0);
    }

    @Test
    void setNbtDirectRequiresFullAccessAndEnforcesCaps() throws Exception {
        Harness h = new Harness(512, ToolRouter.DEFAULT_BULK_CALL_CAP);
        FakeNbt fake = new FakeNbt();
        h.router.setNbt(fake);
        String sid = h.start("nbt-write", 0);

        JsonNode direct = h.ok("set_nbt", "{\"session_id\":\"" + sid + "\",\"target\":\"entity\",\"pos\":[1,65,1],"
            + "\"nbt\":\"{CustomName:\\\"Bessie\\\"}\"}");
        assertTrue(direct.path("merge").asBoolean(), "merge defaults to true");
        assertEquals(List.of("merge:{CustomName:\"Bessie\"}"), fake.writes);

        h.router.setAccessMode(mcai.core.AccessMode.ASK_EVERY_TIME);
        assertEquals("needs_plan", h.err("set_nbt", "{\"session_id\":\"" + sid
            + "\",\"target\":\"entity\",\"pos\":[1,65,1],\"nbt\":\"{CustomName:\\\"X\\\"}\"}").code());
        assertEquals(1, fake.writes.size(), "denied direct write must not reach the provider");

        h.router.setAccessMode(mcai.core.AccessMode.FULL_ACCESS);
        assertEquals("nbt_too_large", h.err("set_nbt", "{\"session_id\":\"" + sid
            + "\",\"target\":\"entity\",\"pos\":[1,65,1],\"nbt\":\"{CustomName:\\\"" + "a".repeat(32768)
            + "\\\"}\"}").code());
        String deep = "{a:".repeat(40) + "1" + "}".repeat(40);
        assertEquals("nbt_too_deep", h.err("set_nbt", "{\"session_id\":\"" + sid
            + "\",\"target\":\"entity\",\"pos\":[1,65,1],\"nbt\":\"" + deep + "\"}").code());

        assertEquals("denied_nbt", h.err("set_nbt", "{\"session_id\":\"" + sid
            + "\",\"target\":\"entity\",\"pos\":[1,65,1],\"nbt\":\"{Command:\\\"say hi\\\"}\"}").code(),
            "command payloads are denied even in fullaccess");
        assertEquals("denied_nbt", h.err("set_nbt", "{\"session_id\":\"" + sid
            + "\",\"target\":\"block_entity\",\"pos\":[7,65,7],\"nbt\":\"{CustomName:\\\"X\\\"}\"}").code());
        assertEquals("out_of_extent", h.err("set_nbt", "{\"session_id\":\"" + sid
            + "\",\"target\":\"block_entity\",\"pos\":[50,65,50],\"nbt\":\"{CustomName:\\\"X\\\"}\"}").code());
    }

    @Test
    void nbtAuditNeverLogsContents() throws Exception {
        Harness h = new Harness(512, ToolRouter.DEFAULT_BULK_CALL_CAP);
        List<String> audit = new ArrayList<>();
        h.router.setPlanAudit(audit::add);
        h.router.setNbt(new FakeNbt());
        String sid = h.start("nbt-audit", 0);
        h.ok("set_nbt", "{\"session_id\":\"" + sid + "\",\"target\":\"entity\",\"pos\":[1,65,1],"
            + "\"nbt\":\"{CustomName:\\\"SecretAgentName\\\"}\"}");
        assertEquals(1, audit.size());
        String line = audit.get(0);
        assertTrue(line.startsWith("nbt audit: who=direct"));
        assertTrue(line.contains("target=entity@1,65,1"));
        assertTrue(line.contains("bytes="));
        assertTrue(line.contains("hash=sha256:"));
        assertFalse(line.contains("SecretAgentName"), "audit must never echo NBT contents");
    }

    @Test
    void planNbtWritesAreAllowlistedAndExecutedInOrder() throws Exception {
        Harness h = new Harness(512, ToolRouter.DEFAULT_BULK_CALL_CAP);
        FakeNbt fake = new FakeNbt();
        h.router.setNbt(fake);
        String sid = h.start("nbt-plan", 0);
        h.router.setAccessMode(mcai.core.AccessMode.AUTO_APPROVE);

        JsonNode ok = h.ok("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"name the cow\","
            + "\"nbt\":[{\"target\":\"entity\",\"pos\":[2,65,2],\"nbt\":\"{CustomName:\\\"Bessie\\\",NoAI:1b}\"}]}");
        assertEquals("executed", ok.path("status").asText());
        assertEquals(1, ok.path("nbt_total").asInt());
        assertEquals(1, ok.path("nbt_executed").asInt());
        assertEquals(List.of("merge:{CustomName:\"Bessie\",NoAI:1b}"), fake.writes);
        assertFalse(ok.toString().contains("Bessie"), "plan view never echoes NBT payloads");

        ToolRouter.Result denied = h.err("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"raw nbt\","
            + "\"nbt\":[{\"target\":\"entity\",\"pos\":[2,65,2],\"nbt\":\"{Health:1f}\"}]}");
        assertFalse(denied.ok());
        assertEquals("denied_nbt", denied.code());
        assertTrue(denied.error().contains("Health"));

        // command payloads are never writable, even plans cannot smuggle them
        assertEquals("denied_nbt", h.err("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"cmd\","
            + "\"nbt\":[{\"target\":\"entity\",\"pos\":[2,65,2],\"nbt\":\"{Command:\\\"say hi\\\"}\"}]}").code());

        // allowlisted block-entity write executes; the adapter deny-list fires for structure blocks
        JsonNode chestPlan = h.ok("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"chest name\","
            + "\"nbt\":[{\"target\":\"block_entity\",\"pos\":[2,64,2],\"nbt\":\"{CustomName:\\\"Loot\\\"}\"}]}");
        assertEquals("executed", chestPlan.path("status").asText(), chestPlan.toString());
        JsonNode structPlan = h.ok("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"struct\","
            + "\"nbt\":[{\"target\":\"block_entity\",\"pos\":[7,65,7],\"nbt\":\"{CustomName:\\\"X\\\"}\"}]}");
        assertEquals("failed", structPlan.path("status").asText());
        assertTrue(structPlan.path("first_error").asText().contains("denied_nbt"));
        assertEquals(0, structPlan.path("nbt_executed").asInt());

        ToolRouter.Result tooMany = h.err("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"too many\","
            + "\"nbt\":[" + ("{\"target\":\"entity\",\"pos\":[2,65,2],\"nbt\":\"{CustomName:\\\"a\\\"}\"},"
                .repeat(17)).replaceAll(",$", "") + "]}");
        assertEquals("schema", tooMany.code());
        assertEquals(2, fake.writes.size(), "allowlisted plan writes executed; denied targets never reached persist");
    }

    @Test
    void planNbtOnlyRejectsEmptyPlans() throws Exception {
        Harness h = new Harness(512, ToolRouter.DEFAULT_BULK_CALL_CAP);
        h.router.setNbt(new FakeNbt());
        String sid = h.start("nbt-empty", 0);
        ToolRouter.Result r = h.err("submit_plan", "{\"session_id\":\"" + sid + "\",\"summary\":\"nothing\"}");
        assertEquals("schema", r.code());
        assertTrue(r.error().contains("nbt"));
    }

    @Test
    void copyRegionChecksExtentAndVolume() throws Exception {
        Harness h = new Harness(512, 8);
        String sid = h.start("region-copy", 0);
        assertEquals("out_of_extent", h.err("copy_region",
            "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[7,64,0],\"max\":[9,64,1]}}").code());
        assertEquals("op_too_large", h.err("copy_region",
            "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[0,64,0],\"max\":[1,64,4]}}").code());
        JsonNode ok = h.ok("copy_region",
            "{\"session_id\":\"" + sid + "\",\"box\":{\"min\":[0,64,0],\"max\":[1,64,1]}}");
        assertTrue(ok.path("seq").asLong() > 0);
    }

    @Test
    void pasteClipboardValidatesRotationMirrorAndAnchor() throws Exception {
        Harness h = new Harness(512, ToolRouter.DEFAULT_BULK_CALL_CAP);
        String sid = h.start("region-paste", 0);
        assertEquals("schema", h.err("paste_clipboard",
            "{\"session_id\":\"" + sid + "\",\"anchor\":[2,64,2],\"rotation\":45}").code());
        assertEquals("schema", h.err("paste_clipboard",
            "{\"session_id\":\"" + sid + "\",\"anchor\":[2,64,2],\"mirror\":\"diagonal\"}").code());
        assertEquals("out_of_extent", h.err("paste_clipboard",
            "{\"session_id\":\"" + sid + "\",\"anchor\":[8,64,0]}").code());
        assertTrue(h.ok("paste_clipboard",
            "{\"session_id\":\"" + sid + "\",\"anchor\":[2,64,2],\"rotation\":90,\"mirror\":\"x\"}")
            .path("seq").asLong() > 0);
    }

    @Test
    void moveRegionEnqueuesThreeGuardedOps() throws Exception {
        Harness h = new Harness(512, ToolRouter.DEFAULT_BULK_CALL_CAP);
        String sid = h.start("region-move", 0);
        JsonNode body = h.ok("move_region", "{\"session_id\":\"" + sid + "\","
            + "\"src\":{\"min\":[0,64,0],\"max\":[1,64,1]},\"dst\":[4,64,4],\"delete_source\":true}");
        assertEquals(3, body.path("ops").asInt());
        assertEquals(3, body.path("executed").asInt());
        assertEquals(0, body.path("remaining").asInt());
        assertFalse(body.path("move_id").asText("").isEmpty());
        assertEquals(3, h.journal.depth(sid), "copy + paste + clear are three journal entries");
    }

    @Test
    void moveRegionReturnsPartialShapeOnLayerOneFailure() throws Exception {
        Harness h = new Harness(512, ToolRouter.DEFAULT_BULK_CALL_CAP);
        String sid = h.start("region-move-partial", 0);
        JsonNode noDelete = h.ok("move_region", "{\"session_id\":\"" + sid + "\","
            + "\"src\":{\"min\":[0,64,0],\"max\":[1,64,1]},\"dst\":[4,64,4]}");
        assertEquals(0, noDelete.path("executed").asInt());
        assertEquals(0, noDelete.path("error_index").asInt());
        assertEquals("schema", noDelete.path("code").asText());
        assertEquals(3, noDelete.path("remaining").asInt());
        JsonNode dstOutside = h.ok("move_region", "{\"session_id\":\"" + sid + "\","
            + "\"src\":{\"min\":[0,64,0],\"max\":[1,64,1]},\"dst\":[7,64,0],\"delete_source\":true}");
        assertEquals(1, dstOutside.path("executed").asInt());
        assertEquals(1, dstOutside.path("error_index").asInt());
        assertEquals("out_of_extent", dstOutside.path("code").asText());
        assertEquals(0, h.journal.depth(sid), "a failed move enqueues nothing");
    }

    @Test
    void regionToolsAreAccessGated() throws Exception {
        Harness h = new Harness(512, ToolRouter.DEFAULT_BULK_CALL_CAP);
        String sid = h.start("region-gate", 0);
        h.router.setAccessMode(mcai.core.AccessMode.ASK_EVERY_TIME);
        for (String tool : List.of("copy_region", "paste_clipboard", "move_region")) {
            ToolRouter.Result r = h.err(tool, "{\"session_id\":\"" + sid + "\","
                + "\"box\":{\"min\":[0,64,0],\"max\":[0,64,0]},\"anchor\":[1,64,1],\"src\":{\"min\":[0,64,0],\"max\":[0,64,0]}}");
            assertEquals("needs_plan", r.code(), tool);
        }
    }
}
