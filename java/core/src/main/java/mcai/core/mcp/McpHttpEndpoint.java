package mcai.core.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import mcai.core.control.ToolRouter;

/**
 * Dependency-free MCP endpoint for embedded mode (JDK HttpServer).
 * Implements the JSON-RPC subset used by MCP hosts: initialize, ping,
 * tools/list, tools/call. Bearer auth; tools return MCP content results.
 */
public final class McpHttpEndpoint implements AutoCloseable {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PROTOCOL_VERSION = "2025-06-18";

    private static final Map<String, String> DESCRIPTIONS = Map.ofEntries(
        Map.entry("session_start", "Reserve an absolute build region (origin+rotation+extent). Required before writes. v0.15 access modes: askeverytime requires requester (online player name that receives the in-game approval prompt); autoapprove/fullaccess keep it optional (validated when present)."),
        Map.entry("submit_plan", "PLAN APPROVAL (v0.15). Submit a build plan: summary (<=512), ops (<=256 batch ops) or ops_batches (<=64 batches, each <=256), and up to 16 typed actions. askeverytime: stores a pending plan, messages the requester with [ACCEPT]/[DENY] buttons (TTL 120s), returns {plan_id,status:'pending',expires_in_s}; poll plan_status. autoapprove/fullaccess: executes immediately (ops batches first, then actions) and returns executed/remaining/batches counters. Execution uses the same journal as apply_ops and stops at the first error (first_error, remaining). Direct mutating calls still return needs_plan outside fullaccess."),
        Map.entry("plan_status", "Read-only plan status by plan_id: pending|approved|denied|expired|executed|failed plus executed/remaining/batches/actions counters and the first error. Never echoes op or NBT payloads."),
        Map.entry("session_end", "Close a session; keep_blocks=false reverts from snapshots."),
        Map.entry("get_status", "Read-only: sessions, queue depth, adapter info."),
        Map.entry("get_heightmap", "Compact top-down height grid (base36) for review."),
        Map.entry("get_players", "Read-only: online players with name, dimension, x/y/z and health."),
        Map.entry("get_world_state", "Read-only: world time and weather."),
        Map.entry("fill_box", "PRIMARY BULK TOOL. Fill an axis-aligned box inside the session extent. Optional holes (1..16 boxes inside the fill box) are skipped, so windows/doors are carved in the same op."),
        Map.entry("wall_run", "SUGAR. Straight 1-thick wall (from/to base endpoints on the x or z axis, height, material) with window/door openings, compiled server-side into ONE fill_box(+holes) op. Door openings start at the base row, windows one row above it; offsets count from `from` toward `to`."),
        Map.entry("floor_slab", "SUGAR. Thin floor slab (box footprint, material, thickness 1..16, default 1) compiled into ONE fill_box op; the top layer sits at box.min.y and thickness extends downward."),
        Map.entry("replace_blocks", "Replace only blocks matching `from` with `to` inside the session extent (mask replace); snapshotted for undo_last."),
        Map.entry("set_block", "Fine-edit only: place ONE block (quota 512/session). Do not use for bulk builds - use fill_box/clone_region/paste_template."),
        Map.entry("clone_region", "PRIMARY BULK TOOL. Copy a region inside the extent to another anchor."),
        Map.entry("copy_region", "SESSION CLIPBOARD (v0.16). Snapshot a box (block id + states + relative pos) into the per-session clipboard; replaces any previous clipboard, cleared on session_end. Volume <= 262144 blocks. Follow with paste_clipboard/move_region."),
        Map.entry("paste_clipboard", "SESSION CLIPBOARD (v0.16). Paste the clipboard at anchor with rotation 0|90|180|270 (clockwise) and mirror none|x|z (mirror in the source frame before rotation); optional replace_air_only. Destination must stay inside the session extent; deny-listed blocks reject the whole paste with denied_block:<id>:<index>; unsupported state transforms reject with state_unsupported:<block>:<property>:<index>. One journaled op, one undo snapshot; adapters without state readback warn states_lost."),
        Map.entry("move_region", "SESSION CLIPBOARD (v0.16). Cut and move: copy src -> paste at dst -> clear src, journaled as 3 ordered ops (copy_region, paste_clipboard, guarded move_clear). delete_source must be true in v1. If the paste stage is rejected the source is left intact (move_aborted). Undo last 2 ops restores both halves. Returns {ticket_id,seq,seq_end,move_id,executed,remaining} or the apply_ops partial shape {executed,error_index,error,remaining}."),
        Map.entry("paste_template", "PRIMARY BULK TOOL. Paste a saved template at an anchor (use for repeated modules)."),
        Map.entry("compose_zone", "PRIMARY BULK TOOL. Paste several templates at anchors in one call to compose a zone."),
        Map.entry("save_template", "Save a region as a portable template (op-JSON)."),
        Map.entry("list_templates", "List saved templates."),
        Map.entry("clear_foundation", "Clear or level ground INSIDE the session extent only."),
        Map.entry("queue_control", "Pause, resume, or cancel the session's placement queue."),
        Map.entry("undo_last", "Revert the last N applied ops from snapshots (also despawns tracked entities)."),
        Map.entry("capture_view", "Vision hook: ir digest / heightmap grid / topdown_png PNG preview capped to max_size px on the longest side (32..1024, default 512; nearest-neighbour downsample) with width/height/scale metadata. Prefer get_heightmap or scan_region for large zones."),
        Map.entry("spawn_armor_stand", "Decoration: spawn an armor stand (pose preset, small/invisible/arms, held_item, yaw). Tracked per session for undo_last/session_end."),
        Map.entry("spawn_display", "Decoration: spawn a Java display entity (item|block|text) with scale, yaw and billboard; needs entity_decor capability."),
        Map.entry("spawn_item_frame", "Decoration: spawn an item frame facing north/south/east/west/up/down with an optional item."),
        Map.entry("summon_mob", "Decoration: summon a namespaced mob type at pos with an optional custom name. Tracked per session."),
        Map.entry("search_registry", "Read-only catalog search over block, entity, item or dimension ids (substring match on minecraft:<path>); paged, limit <= 50. A dimension query returns minecraft:overworld/the_nether/the_end plus datapack dimensions when the adapter can enumerate them. Use before building to avoid guessing ids."),
        Map.entry("apply_ops", "BULK BATCH TOOL. Run 1..256 world ops (set_block/fill_box/replace_blocks/clone_region/paste_template/clear_foundation) in ONE call, in order; each op is journaled separately so undo_last still reverts step by step. Stops at the first invalid op and returns {executed, error_index, error, remaining}; earlier ops still run."),
        Map.entry("plan_layout", "SERVER-SIDE PLANNER. Compute every coordinate for a multi-floor hotel block (corridor along X, two room rows, perimeter windows, ground door, corner columns, optional stair core) from compact params. Returns {ok, ops|ops_batches, summary{rooms_per_floor,total_rooms,ops_count,batches,blocks_estimate}} WITHOUT executing; ops are fill_box/wall_run/floor_slab ready for apply_ops; plans above 256 ops return ops_batches (arrays of <=256 ops) instead of ops - apply each batch through apply_ops. Limits are advisory: params beyond the recommended envelope (footprint<=256/side, floors<=64, floor_height<=16, corridor<=16, room<=64, window_spacing<=32, stair<=32, blocks_estimate<=300000) return code needs_confirmation with {beyond, blocks_estimate, advice}; ask the user, then re-call with confirm:true to proceed and receive the same list as warnings[]. Beyond the hard caps (footprint<=1024/side, floors<=256, floor_height<=32, corridor<=64, room<=256, window_spacing<=64, stair<=128, blocks_estimate<=2000000) returns code too_large; confirm cannot bypass. Fit failures return {ok:false, code:'fit', error, suggestions}; a failing footprint side beyond the recommended envelope also gets a machine-readable suggestions.compose hint. apply=true enqueues via apply_ops (requires session_id). Deterministic, no LLM."),
        Map.entry("scan_region", "Read-only compact scan of a box inside the session extent: top-12 palette (id+count), min/max top height, water/lava flags. detail=palette|height|both (default both). Text-only."),
        Map.entry("scan_light", "Read-only light scan of a box inside the session extent (v0.18): block/sky/effective light 0..15, min/max/avg + 16-bin histogram per channel, dark cells below threshold (default 8) capped at 256 rows with dark_total/truncated. Java effective=max(block,sky); Bedrock returns total-only effective with block/sky=null and supports boxes <=8192 cells. Returns light_unsupported when read_light=false."),
        Map.entry("get_block", "Read one block inside the session extent: namespaced id plus block state properties. block=null for air."),
        Map.entry("verify_plan", "Read-only PASS/FAIL check of built blocks vs expected ops (set_block/fill_box/wall_run/floor_slab) or cells, optional box. Compares ids (states ignored); returns at most 10 mismatches."),
        Map.entry("find_blocks", "Read-only search: every position of 1..16 block ids inside a box of the session extent, as {positions:[{pos,id}], total, truncated} with at most 256 positions. Text-only."),
        Map.entry("get_entities", "Read-only list of non-player entities (type, uuid, pos) inside the session extent or box; at most 256 rows with total/truncated flags."),
        Map.entry("get_biome", "Read-only dominant biome of a box inside the session extent plus top-3 biome counts, sampled per column at the box mid-Y."),
        Map.entry("clear_entities", "CLEAR ENTITIES (v0.17): remove non-player entities inside the session extent or box, filtered by types (default minecraft:item + minecraft:experience_orb). Named entities are preserved unless include_named:true; limit 1..512 (default 256). Returns {removed, by_type, truncated}. Paper embedded reference; other adapters return entity_clear_unsupported."),
        Map.entry("build_guide", "Read-only curated aesthetics checklist (no session_id, no LLM): composition|palette|lighting|proportions|detailing|loop. Omit topic to get every topic; unknown topic returns code invalid_topic listing valid topics."),
        Map.entry("teleport_player", "ACTION (on by default since v0.15.0; set enable-actions=false on the adapter to disable). Teleport an online player by exact name to block coordinates. Typed args only; no free-form commands."),
        Map.entry("give_item", "ACTION (on by default since v0.15.0; set enable-actions=false on the adapter to disable). Give 1..64 of a namespaced item id to an online player; rejects when the inventory cannot hold the stack."),
        Map.entry("send_message", "ACTION (on by default since v0.15.0; set enable-actions=false on the adapter to disable). Send a private chat message (<=256 chars) to one online player; not a broadcast."),
        Map.entry("set_time", "ACTION (on by default since v0.15.0; set enable-actions=false on the adapter to disable). Set world time: day|noon|night|midnight or an explicit tick value 0..24000."),
        Map.entry("set_weather", "ACTION (on by default since v0.15.0; set enable-actions=false on the adapter to disable). Set world weather clear|rain|thunder with an optional duration_s (1..3600) before clear is restored (best-effort)."),
        Map.entry("play_sound", "ACTION (on by default since v0.15.0; set enable-actions=false on the adapter to disable). Play a namespaced sound id for one online player (player) or at block coords (pos); exactly one of player|pos."),
        Map.entry("get_nbt", "READ-ONLY NBT (v0.15): serialize one entity (uuid or pos) or block entity (pos) inside the session extent as SNBT (<=32KB, depth<=32); optional path projects a compound subtree. Requires adapter capability nbt_read; code nbt_unsupported otherwise. Player NBT is never exposed."),
        Map.entry("set_nbt", "NBT WRITE (v0.15): merge (default) or replace SNBT (<=32KB, depth<=32) onto one entity (uuid|pos) or block entity (pos) inside the session extent. fullaccess: direct writes except the deny-list (bedrock/barrier/command_block/structure_block/jigsaw) and always-denied keys (Command, clickEvent, pages, selectors, UUID). askeverytime|autoapprove: direct calls return needs_plan - submit writes in submit_plan.nbt (allowlist: CustomName, CustomNameVisible, PersistenceRequired, NoAI, Silent, Invulnerable, Attributes, Item; replace is fullaccess-only). Audit records target/size/hash only."),
        Map.entry("list_block_states", "READ-ONLY block-state catalog (v0.16): valid properties and allowed values for one block id (e.g. minecraft:oak_stairs -> facing/half/shape/waterlogged). Bounded to 32 properties and 64 values per property. No session_id. Requires adapter capability state_enum; code state_unsupported otherwise."),
        Map.entry("edit_block_states", "DEBUG-STICK STATE EDIT (v0.16): patch block state properties of ONE block inside the session extent while preserving its block id. Reads the current block, validates every patch key/value against the adapter block-state registry (code state_invalid names block/property), merges only the given keys, then applies through one journaled set_block op (fine-edit quota + one undo). Rejects air and deny-listed ids (not_editable). merge=false is rejected; this is block states only, never NBT. Replies before/after states plus changed keys and seq.")
    );

    private final HttpServer server;
    private volatile Set<String> tokens;
    private final ToolRouter router;
    private final String version;

    public McpHttpEndpoint(String host, int port, Set<String> tokens, ToolRouter router, String version) throws IOException {
        this.tokens = tokens;
        this.router = router;
        this.version = version;
        this.server = HttpServer.create(new InetSocketAddress(host, port), 0);
        this.server.setExecutor(Executors.newFixedThreadPool(2));
        this.server.createContext("/health", ex -> respond(ex, 200, MAPPER.createObjectNode().put("ok", true)));
        this.server.createContext("/mcp", this::handleMcp);
    }

    /** Live token rotation: the previous token stops working immediately. */
    public void rotateToken(String newToken) {
        this.tokens = Set.of(newToken);
    }

    public void start() {
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handleMcp(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, MAPPER.createObjectNode().put("error", "method not allowed"));
            return;
        }
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        String token = auth != null && auth.startsWith("Bearer ") ? auth.substring(7).trim() : "";
        if (token.isEmpty() || !tokens.contains(token)) {
            respond(ex, 401, MAPPER.createObjectNode().put("error", "unauthorized"));
            return;
        }
        JsonNode req;
        try (InputStream in = ex.getRequestBody()) {
            req = MAPPER.readTree(in);
        } catch (IOException e) {
            respond(ex, 200, jsonRpcError(null, -32700, "parse error", null));
            return;
        }
        ObjectNode resp = dispatch(req);
        respond(ex, 200, resp);
    }

    private ObjectNode dispatch(JsonNode req) {
        JsonNode id = req.get("id");
        String method = req.path("method").asText("");
        JsonNode params = req.path("params");
        switch (method) {
            case "initialize": {
                ObjectNode result = MAPPER.createObjectNode();
                result.put("protocolVersion", PROTOCOL_VERSION);
                result.putObject("capabilities").putObject("tools");
                ObjectNode info = result.putObject("serverInfo");
                info.put("name", "mc-ai-mcp-embedded");
                info.put("version", version);
                return jsonRpcResult(id, result);
            }
            case "ping":
                return jsonRpcResult(id, MAPPER.createObjectNode());
            case "tools/list":
                return jsonRpcResult(id, toolsList());
            case "tools/call": {
                ToolRouter.Result r = router.handle(params.path("name").asText(""), params.path("arguments"), "embedded");
                ObjectNode result = MAPPER.createObjectNode();
                ArrayNode content = result.putArray("content");
                ObjectNode text = content.addObject();
                text.put("type", "text");
                String payload;
                try {
                    payload = r.ok() ? MAPPER.writeValueAsString(r.body())
                        : MAPPER.writeValueAsString(Map.of("error", r.error(), "code", r.code()));
                } catch (IOException e) {
                    payload = "{\"error\":\"serialization_failed\"}";
                }
                text.put("text", payload);
                if (!r.ok()) result.put("isError", true);
                return jsonRpcResult(id, result);
            }
            default:
                return jsonRpcError(id, -32601, "method not found: " + method, null);
        }
    }

    private ObjectNode toolsList() {
        ObjectNode result = MAPPER.createObjectNode();
        ArrayNode tools = result.putArray("tools");
        for (Map.Entry<String, String> e : DESCRIPTIONS.entrySet()) {
            ObjectNode t = tools.addObject();
            t.put("name", e.getKey());
            t.put("description", e.getValue());
            t.set("inputSchema", schemaFor(e.getKey()));
        }
        return result;
    }

    private JsonNode schemaFor(String name) {
        try (InputStream in = getClass().getResourceAsStream("/tool-schemas/" + name + ".json")) {
            if (in != null) return MAPPER.readTree(in);
        } catch (IOException ignored) {
            // fall through to the permissive schema
        }
        ObjectNode fallback = MAPPER.createObjectNode();
        fallback.put("type", "object");
        return fallback;
    }

    private static ObjectNode jsonRpcResult(JsonNode id, JsonNode result) {
        ObjectNode out = MAPPER.createObjectNode();
        out.put("jsonrpc", "2.0");
        out.set("id", id);
        out.set("result", result);
        return out;
    }

    private static ObjectNode jsonRpcError(JsonNode id, int code, String message, JsonNode data) {
        ObjectNode out = MAPPER.createObjectNode();
        out.put("jsonrpc", "2.0");
        if (id != null) out.set("id", id);
        ObjectNode err = out.putObject("error");
        err.put("code", code);
        err.put("message", message);
        if (data != null) err.set("data", data);
        return out;
    }

    private static void respond(HttpExchange ex, int status, JsonNode body) throws IOException {
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("content-type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }
}
