package mcai.core.control;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import mcai.core.AccessMode;
import mcai.core.Bounds;
import mcai.core.DeniedBlocks;
import mcai.core.Rotation;

/**
 * 40-tool router with layer-1 guardrails — parity with the TS handlers.
 * Mutating tools enqueue into the OpJournal and kick a drainer; execution
 * (and acks) happen on the world thread via {@link Applier}.
 * Sugar ops (wall_run/floor_slab) compile to fill_box(+holes) before enqueue,
 * so adapters only ever execute the base op IR.
 */
public final class ToolRouter {
    public static final ObjectMapper MAPPER = new ObjectMapper();

    public record Result(boolean ok, JsonNode body, String error, String code) {
        public static Result ok(JsonNode body) { return new Result(true, body, null, null); }
        public static Result err(String code, String message) { return new Result(false, null, message, code); }
    }

    /** Applies one op on the world thread and acks the journal. */
    public interface Applier {
        void apply(String sessionId, OpJournal.JOp op, SessionRegistry.Session session);
    }

    /** Kicks a drain (plugin: schedule a tick task; tests: run inline). */
    public interface Drainer {
        void kick(String sessionId);
    }

    /** Heightmap of the current world over the session extent. */
    public interface HeightmapProvider {
        List<String> heightmap(SessionRegistry.Session session);
    }

    private final SessionRegistry sessions;
    private final OpJournal journal;
    private final Applier applier;
    private final Drainer drainer;
    private final HeightmapProvider heightmap;
    private final LongSupplier clock;
    private final int fineEditMaxCalls;
    private final long bulkOpsPerCall;
    private final Map<String, Integer> fineEditUsed = new HashMap<>();
    private final Set<String> templates = new HashSet<>();
    private final Set<String> builtinTemplates = new HashSet<>();
    private volatile boolean entityDecor;
    private volatile boolean blockStates;
    private volatile boolean registrySearch;
    private volatile Providers.Registry registryProvider = kind -> List.of();
    private volatile Providers.Errors errorProvider = sid -> List.of();
    private volatile Providers.Deep deepReader;
    private volatile Providers.MapRead mapReader;
    private volatile Providers.Light lightReader;
    private volatile Providers.EntityClear entityClear;
    private volatile Providers.Actions actions;
    private volatile boolean actionsEnabled;
    private volatile Providers.Nbt nbt;
    private volatile Providers.BlockStates stateEditor;
    private volatile java.util.function.Consumer<String> actionAudit = line -> { };
    private volatile java.util.function.Consumer<String> stateAudit = line -> { };
    private volatile java.util.function.Consumer<String> planAudit = line -> { };
    private volatile Providers.PlanPrompt planPrompt;
    private volatile Set<String> deniedBlocks = DeniedBlocks.DEFAULT;
    private volatile AccessMode accessMode = AccessMode.DEVELOPMENT_DEFAULT;
    private final PlanRegistry plans = new PlanRegistry();
    private final Map<String, String> sessionRequesters = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.regex.Pattern REQUESTER_NAME =
        java.util.regex.Pattern.compile("[A-Za-z0-9_]{1,32}");

    /** Decoration tools routed through the journal like other mutating ops. */
    private static final Set<String> ENTITY_TOOLS = Set.of(
        "spawn_armor_stand", "spawn_display", "spawn_item_frame", "summon_mob");

    /** Typed live-action tools allowed inside a plan. */
    private static final Set<String> ACTION_TOOLS = Set.of(
        "teleport_player", "give_item", "send_message", "set_time", "set_weather", "play_sound");

    /** World ops allowed inside apply_ops (no session/control/spawn tools). */
    private static final Set<String> BATCH_OPS = Set.of(
        "set_block", "fill_box", "replace_blocks", "clone_region", "paste_template", "clear_foundation",
        "wall_run", "floor_slab");
    private static final int BATCH_MAX_OPS = 256;

    /** Per-op chunk size for bulk ops; keeps every applied op bounded for TPS. */
    public static final int CHUNK_BLOCKS = 2048;
    /** Default per-CALL cap for bulk ops (64^3). */
    public static final long DEFAULT_BULK_CALL_CAP = 262_144;
    /** save_template stays one-tick; keep module-scale to avoid stalls. */
    public static final long SAVE_TEMPLATE_MAX_BLOCKS = 8192;
    /** scan_region bound: full-box palette walks every cell. */
    public static final long SCAN_MAX_CELLS = 1_048_576;
    /** verify_plan expected-cell bound after op expansion. */
    public static final long VERIFY_MAX_CELLS = 262_144;
    /** edit_block_states patch bounds (keys per patch, value characters). */
    public static final int STATE_PATCH_MAX_KEYS = 32;
    public static final int STATE_VALUE_MAX_CHARS = 64;

    public ToolRouter(SessionRegistry sessions, OpJournal journal, Applier applier, Drainer drainer,
                      HeightmapProvider heightmap, LongSupplier clock, int fineEditMaxCalls, long bulkOpsPerCall) {
        this.sessions = sessions;
        this.journal = journal;
        this.applier = applier;
        this.drainer = drainer;
        this.heightmap = heightmap;
        this.clock = clock;
        this.fineEditMaxCalls = fineEditMaxCalls;
        this.bulkOpsPerCall = bulkOpsPerCall;
    }

    public Set<String> templates() {
        return Set.copyOf(templates);
    }

    public Set<String> builtinTemplates() {
        return Set.copyOf(builtinTemplates);
    }

    /** Registers a prefab shipped inside the jar (still listed by list_templates). */
    public void registerBuiltinTemplate(String name) {
        templates.add(name);
        builtinTemplates.add(name);
    }

    /** Adapter capability flags advertised by session_start (set by the platform once the writer is wired). */
    public void setCapabilities(boolean entityDecor, boolean blockStates) {
        this.entityDecor = entityDecor;
        this.blockStates = blockStates;
    }

    /** Wires the registry catalog; advertises registry_search once a provider is set. */
    public void setRegistryProvider(Providers.Registry provider) {
        this.registryProvider = provider == null ? kind -> List.of() : provider;
        this.registrySearch = provider != null;
    }

    /** Wires recent op failures surfaced by get_status; null restores the empty default. */
    public void setErrorProvider(Providers.Errors provider) {
        this.errorProvider = provider == null ? sid -> List.of() : provider;
    }

    /** Wires deep block readback; enables read_deep (scan_region/get_block/verify_plan). */
    public void setDeepReader(Providers.Deep reader) {
        this.deepReader = reader;
    }

    /** Wires box map reads; enables read_map/read_entities (find_blocks/get_entities/get_biome). */
    public void setMapReader(Providers.MapRead reader) {
        this.mapReader = reader;
    }

    /** Wires light scans; enables read_light (scan_light). */
    public void setLightReader(Providers.Light reader) {
        this.lightReader = reader;
    }

    public void setEntityClear(Providers.EntityClear clearer) {
        this.entityClear = clearer;
    }

    /** Wires opt-in live actions; the actions capability stays false unless enabled. */
    public void setActions(Providers.Actions provider, boolean enabled) {
        this.actions = provider;
        this.actionsEnabled = enabled;
    }

    /** Wires NBT read/write (Paper NMS reflection); enables nbt_read/nbt_write capabilities. */
    public void setNbt(Providers.Nbt provider) {
        this.nbt = provider;
    }

    /** Wires block-state read/enumeration; enables state_edit/state_enum capabilities. */
    public void setStateEditor(Providers.BlockStates provider) {
        this.stateEditor = provider;
    }

    /** Audit sink; platforms pass their INFO logger. One line per action call. */
    public void setActionAudit(java.util.function.Consumer<String> sink) {
        this.actionAudit = sink == null ? line -> { } : sink;
    }

    /** Audit sink for block-state edits (keys only, never values). */
    public void setStateAudit(java.util.function.Consumer<String> sink) {
        this.stateAudit = sink == null ? line -> { } : sink;
    }

    /** Audit sink for plan submit/approve/deny/expire lines. */
    public void setPlanAudit(java.util.function.Consumer<String> sink) {
        this.planAudit = sink == null ? line -> { } : sink;
    }

    /** Wires the askeverytime chat prompt (Paper buttons); null disables the out-of-band prompt. */
    public void setPlanPrompt(Providers.PlanPrompt prompt) {
        this.planPrompt = prompt;
    }

    /** User-configurable deny-list; null restores the default three blocked ids. */
    public void setDeniedBlocks(Set<String> ids) {
        this.deniedBlocks = ids == null ? DeniedBlocks.DEFAULT : Set.copyOf(ids);
    }

    /** Access policy read per call; switching applies live. */
    public void setAccessMode(AccessMode mode) {
        this.accessMode = mode == null ? AccessMode.DEVELOPMENT_DEFAULT : mode;
    }

    public AccessMode getAccessMode() {
        return accessMode;
    }

    /** Direct-call tools that need an approved plan outside fullaccess. */
    private static final Set<String> ACCESS_GATED_TOOLS = Set.of(
        "set_block", "fill_box", "replace_blocks", "clone_region", "paste_template", "save_template",
        "copy_region", "paste_clipboard", "move_region",
        "clear_foundation", "wall_run", "floor_slab", "undo_last", "apply_ops", "compose_zone",
        "spawn_armor_stand", "spawn_display", "spawn_item_frame", "summon_mob",
        "teleport_player", "give_item", "send_message", "set_time", "set_weather", "play_sound",
        "set_nbt", "edit_block_states", "clear_entities");

    private Result accessGate(String tool, JsonNode args) {
        if (accessMode == AccessMode.FULL_ACCESS) return null;
        boolean gated = ACCESS_GATED_TOOLS.contains(tool)
            || (tool.equals("plan_layout") && args.path("apply").asBoolean(false));
        if (!gated) return null;
        return Result.err("needs_plan", "access mode " + accessMode.id() + " requires an approved plan for "
            + tool + "; set /aibuild access fullaccess to allow direct calls");
    }

    /** Denied block id for a world op payload, or null when the op places no block. */
    private static String placedBlockId(String tool, JsonNode a) {
        return switch (tool) {
            case "set_block", "fill_box" -> a.path("block").asText("");
            case "wall_run", "floor_slab" -> a.path("material").asText("");
            case "replace_blocks" -> a.path("to").asText("");
            default -> null;
        };
    }

    private Result composeZone(JsonNode a) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        sessions.expireStale(clock.getAsLong());
        JsonNode placements = a.path("placements");
        if (!placements.isArray() || placements.size() < 1 || placements.size() > 64) {
            return Result.err("schema", "placements must be an array of 1..64 entries");
        }
        for (JsonNode p : placements) {
            String name = p.path("template").asText("");
            if (!templates.contains(name)) return Result.err("unknown_template", "unknown template: " + name);
            JsonNode anchor = p.path("anchor");
            if (!anchor.isArray() || anchor.size() != 3) {
                return Result.err("schema", "anchor must be [x,y,z]");
            }
            Bounds pt = new Bounds(anchor.get(0).asInt(), anchor.get(1).asInt(), anchor.get(2).asInt(), 1, 1, 1);
            if (!sessions.contains(s, pt)) return Result.err("out_of_extent", "anchor outside session extent");
        }
        long first = 0;
        long last = 0;
        int n = 0;
        for (JsonNode p : placements) {
            ObjectNode payload = MAPPER.createObjectNode();
            payload.put("session_id", s.id());
            payload.put("template", p.path("template").asText(""));
            ArrayNode anchor = payload.putArray("anchor");
            p.path("anchor").forEach(anchor::add);
            OpJournal.JOp op = journal.enqueue(s.id(), "paste_template", payload);
            if (first == 0) first = op.seq();
            last = op.seq();
            n++;
        }
        drainer.kick(s.id());
        ObjectNode out = MAPPER.createObjectNode();
        out.put("ticket_id", s.id() + ":" + first);
        out.put("seq", first);
        out.put("seq_end", last);
        out.put("placements", n);
        return Result.ok(out);
    }

    public Result handle(String tool, JsonNode args) {
        return handle(tool, args, "internal");
    }

    /** Same dispatch with an audit "who" label (embedded endpoint / broker adapter). */
    public Result handle(String tool, JsonNode args, String who) {
        try {
            Result gate = accessGate(tool, args);
            if (gate != null) return gate;
            return switch (tool) {
                case "session_start" -> sessionStart(args);
                case "session_end" -> sessionEnd(args);
                case "get_status" -> getStatus(args);
                case "get_heightmap" -> getHeightmap(args, false);
                case "get_players" -> getPlayers();
                case "get_world_state" -> getWorldState();
                case "search_registry" -> searchRegistry(args);
                case "build_guide" -> buildGuide(args);
                case "scan_region" -> scanRegion(args);
                case "scan_light" -> scanLight(args);
                case "get_block" -> getBlock(args);
                case "verify_plan" -> verifyPlan(args);
                case "find_blocks" -> findBlocks(args);
                case "get_entities" -> getEntities(args);
                case "clear_entities" -> clearEntities(args);
                case "get_biome" -> getBiome(args);
                case "capture_view" -> getHeightmap(args, true);
                case "queue_control" -> queueControl(args);
                case "list_templates" -> listTemplates();
                case "compose_zone" -> composeZone(args);
                case "apply_ops" -> applyOps(args);
                case "submit_plan" -> submitPlan(args);
                case "plan_status" -> planStatus(args);
                case "get_nbt" -> getNbt(args);
                case "set_nbt" -> setNbt(args);
                case "list_block_states" -> listBlockStates(args);
                case "edit_block_states" -> editBlockStates(args, who);
                case "plan_layout" -> planLayout(args);
                case "teleport_player", "give_item", "send_message", "set_time", "set_weather", "play_sound"
                    -> action(tool, args, who);
                case "copy_region", "paste_clipboard", "move_region" -> mutate(tool, args);
                case "fill_box", "replace_blocks", "set_block", "clone_region", "paste_template", "save_template", "clear_foundation", "undo_last",
                     "spawn_armor_stand", "spawn_display", "spawn_item_frame", "summon_mob",
                     "wall_run", "floor_slab"
                    -> mutate(tool, args);
                default -> Result.err("unknown_tool", "unknown tool");
            };
        } catch (RuntimeException e) {
            return Result.err("internal", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    private Result sessionStart(JsonNode a) {
        JsonNode origin = a.path("origin");
        if (!origin.isArray() || origin.size() != 3) return Result.err("schema", "origin must be [x,y,z]");
        JsonNode extent = a.path("extent");
        int dx = extent.path("dx").asInt(0);
        int dy = extent.path("dy").asInt(0);
        int dz = extent.path("dz").asInt(0);
        if (dx <= 0 || dy <= 0 || dz <= 0) return Result.err("schema", "extent must be positive");
        int rotation = a.path("rotation").asInt(0);
        String requester = a.path("requester").asText("").trim();
        if (!requester.isEmpty()) {
            String err = validateRequester(requester);
            if (err != null) return requesterError(err, requester);
        } else if (accessMode == AccessMode.ASK_EVERY_TIME) {
            return Result.err("requester_required",
                "access mode askeverytime requires requester (online player name that receives the approval prompt)");
        }
        try {
            SessionRegistry.Session s = sessions.start(new SessionRegistry.StartInput(
                a.path("name").asText("session"), a.path("adapter_id").asText("paper-1"),
                origin.get(0).asInt(), origin.get(1).asInt(), origin.get(2).asInt(), Rotation.of(rotation),
                dx, dy, dz, a.path("fine_edit").asBoolean(false), clock.getAsLong()));
            if (!requester.isEmpty()) sessionRequesters.put(s.id(), requester);
            ObjectNode out = MAPPER.createObjectNode();
            out.put("id", s.id());
            out.put("name", s.name());
            out.put("adapterId", s.adapterId());
            if (!requester.isEmpty()) out.put("requester", requester);
            ObjectNode caps = out.putObject("capabilities");
            caps.put("topdown_png", true);
            caps.put("native_templates", true);
            caps.put("entity_decor", entityDecor);
            caps.put("block_states", blockStates);
            caps.put("registry_search", registrySearch);
            caps.put("read_deep", deepReader != null);
            caps.put("read_map", mapReader != null);
            caps.put("read_entities", mapReader != null);
            caps.put("read_light", lightReader != null);
            caps.put("actions", actionsEnabled && actions != null);
            caps.put("nbt_read", nbt != null);
            caps.put("nbt_write", nbt != null);
            caps.put("state_edit", stateEditor != null);
            caps.put("state_enum", stateEditor != null);
            caps.put("plan_approval", accessMode != AccessMode.ASK_EVERY_TIME || planPrompt != null);
            out.putObject("budget").put("fineEditMaxCalls", fineEditMaxCalls).put("bulkOpsPerCall", bulkOpsPerCall);
            return Result.ok(out);
        } catch (IllegalStateException e) {
            return Result.err(e.getMessage().contains("overlap") ? "session_overlap" : "out_of_extent", e.getMessage());
        }
    }

    private Result sessionEnd(JsonNode a) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        journal.cancelAll(s.id());
        boolean keepBlocks = a.path("keep_blocks").asBoolean(true);
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("session_id", s.id());
        payload.put("keep_blocks", keepBlocks);
        journal.enqueue(s.id(), "session_end", payload);
        sessions.end(s.id());
        plans.clear(s.id());
        sessionRequesters.remove(s.id());
        drainer.kick(s.id());
        ObjectNode out = MAPPER.createObjectNode();
        out.put("id", s.id());
        out.put("reverted", !keepBlocks);
        return Result.ok(out);
    }

    private Result getStatus(JsonNode a) {
        sessions.expireStale(clock.getAsLong());
        ObjectNode out = MAPPER.createObjectNode();
        ArrayNode list = out.putArray("sessions");
        ArrayNode queue = out.putArray("queue");
        for (SessionRegistry.Session s : sessions.list()) {
            ObjectNode n = list.addObject();
            n.put("id", s.id());
            n.put("name", s.name());
            n.put("adapterId", s.adapterId());
            queue.addObject().put("session_id", s.id()).put("depth", journal.depth(s.id()));
            List<Providers.RecentError> errors = errorProvider.recent(s.id());
            if (errors != null && !errors.isEmpty()) {
                ArrayNode errs = n.putArray("recent_errors");
                for (Providers.RecentError e : errors.subList(Math.max(0, errors.size() - 3), errors.size())) {
                    errs.addObject().put("seq", e.seq()).put("op", e.op())
                        .put("code", e.code()).put("message", e.message());
                }
            }
        }
        out.putArray("adapters").addObject().put("adapterId", "embedded").put("online", true);
        return Result.ok(out);
    }

    private volatile Providers.Players playerProvider = () -> java.util.List.of();
    private volatile Providers.World worldProvider = () -> java.util.Map.of("time", 0L, "weather", "clear");

    public void setPlayerProvider(Providers.Players provider) {
        this.playerProvider = provider;
    }

    public void setWorldProvider(Providers.World provider) {
        this.worldProvider = provider;
    }

    private Result getPlayers() {
        ObjectNode out = MAPPER.createObjectNode();
        ArrayNode arr = out.putArray("players");
        for (var p : playerProvider.players()) arr.add(MAPPER.valueToTree(p));
        return Result.ok(out);
    }

    private Result getWorldState() {
        ObjectNode out = MAPPER.createObjectNode();
        out.set("world", MAPPER.valueToTree(worldProvider.world()));
        return Result.ok(out);
    }

    private Result searchRegistry(JsonNode a) {
        String kind = a.path("kind").asText("");
        if (!kind.equals("block") && !kind.equals("entity")
            && !kind.equals("item") && !kind.equals("dimension")) {
            return Result.err("schema", "kind must be block|entity|item|dimension");
        }
        RegistrySearch.Page page = RegistrySearch.search(
            registryProvider.ids(kind), a.path("query").asText(""),
            a.path("limit").asInt(RegistrySearch.MAX_LIMIT), a.path("page").asInt(0));
        ObjectNode out = MAPPER.createObjectNode();
        ArrayNode ids = out.putArray("ids");
        page.ids().forEach(ids::add);
        out.put("total", page.total());
        out.put("has_more", page.hasMore());
        return Result.ok(out);
    }

    /** build_guide: curated aesthetics checklist; read-only, no session. */
    private Result buildGuide(JsonNode a) {
        String topic = a.path("topic").asText("");
        if (!topic.isEmpty() && !BuildGuide.BUILD_GUIDE.containsKey(topic)) {
            return Result.err("invalid_topic",
                "invalid_topic: " + topic + "; valid topics: " + String.join("|", BuildGuide.TOPICS));
        }
        return Result.ok(BuildGuide.reply(topic));
    }

    /**
     * Action dispatch: config gate first (enable-actions default true since v0.15.0),
     * then layer-2 typed-arg validation, then the platform provider. Every call
     * emits exactly one audit line via the platform INFO sink.
     */
    private Result action(String tool, JsonNode a, String who) {
        long startNanos = System.nanoTime();
        Result r;
        Providers.Actions provider = actions;
        if (!actionsEnabled || provider == null) {
            r = Result.err("actions_disabled",
                "opt-in actions are off; set enable-actions=true (or MC_AI_ENABLE_ACTIONS) in the adapter config and restart");
        } else {
            String err = Actions.validate(tool, a);
            if (err != null) {
                r = Result.err("schema", err);
            } else {
                try {
                    r = Result.ok(Actions.run(provider, tool, a));
                } catch (ActionError e) {
                    r = Result.err(e.getCode(), e.getMessage());
                } catch (UnsupportedOperationException e) {
                    r = Result.err("adapter_unsupported", "action not supported on this adapter");
                } catch (RuntimeException e) {
                    r = Result.err("action_failed",
                        e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                }
            }
        }
        long ms = (System.nanoTime() - startNanos) / 1_000_000;
        String line = "action audit: who=" + who + " tool=" + tool + " args=" + Actions.summarize(tool, a)
            + " result=" + (r.ok() ? "ok" : "error(" + r.code() + ")") + " dur=" + ms + "ms";
        try {
            actionAudit.accept(line);
        } catch (RuntimeException ignored) {
            // logging must never break dispatch
        }
        return r;
    }

    private Result scanRegion(JsonNode a) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        sessions.expireStale(clock.getAsLong());
        Bounds b = boundsOf(a);
        if (b == null) return Result.err("schema", "box must be {min:[x,y,z],max:[x,y,z]}");
        if (!sessions.contains(s, b)) return Result.err("out_of_extent", "box outside session extent");
        if (b.volume() > SCAN_MAX_CELLS) return Result.err("op_too_large", "scan box too large; split the region");
        String detail = a.path("detail").asText("both");
        if (!detail.equals("palette") && !detail.equals("height") && !detail.equals("both")) {
            return Result.err("schema", "detail must be palette|height|both");
        }
        Providers.Deep reader = deepReader;
        if (reader == null) return Result.err("adapter_unsupported", "adapter does not support scan_region");
        ObjectNode out = reader.scan(b.x(), b.y(), b.z(), b.maxX(), b.maxY(), b.maxZ(),
            !detail.equals("height"), !detail.equals("palette"));
        out.put("detail", detail);
        return Result.ok(out);
    }

    private Result scanLight(JsonNode a) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        sessions.expireStale(clock.getAsLong());
        Bounds b = boundsOf(a);
        if (b == null) return Result.err("schema", "box must be {min:[x,y,z],max:[x,y,z]}");
        if (!sessions.contains(s, b)) return Result.err("out_of_extent", "box outside session extent");
        if (b.volume() > SCAN_MAX_CELLS) return Result.err("op_too_large", "scan_light box too large; split the region");
        int threshold = 8;
        JsonNode tn = a.path("threshold");
        if (!tn.isMissingNode() && !tn.isNull()) {
            if (!tn.isIntegralNumber() || tn.asInt() < 0 || tn.asInt() > 15) {
                return Result.err("schema", "threshold must be an integer 0..15");
            }
            threshold = tn.asInt();
        }
        Providers.Light reader = lightReader;
        if (reader == null) return Result.err("light_unsupported", "adapter does not support scan_light (read_light=false)");
        return Result.ok(reader.scan(b.x(), b.y(), b.z(), b.maxX(), b.maxY(), b.maxZ(), threshold));
    }

    private Result getBlock(JsonNode a) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        sessions.expireStale(clock.getAsLong());
        JsonNode pos = a.path("pos");
        if (!pos.isArray() || pos.size() != 3) return Result.err("schema", "pos must be [x,y,z]");
        Bounds point = new Bounds(pos.get(0).asInt(), pos.get(1).asInt(), pos.get(2).asInt(), 1, 1, 1);
        if (!sessions.contains(s, point)) return Result.err("out_of_extent", "pos outside session extent");
        Providers.Deep reader = deepReader;
        if (reader == null) return Result.err("adapter_unsupported", "adapter does not support get_block");
        ObjectNode block = reader.block(pos.get(0).asInt(), pos.get(1).asInt(), pos.get(2).asInt());
        ObjectNode out = MAPPER.createObjectNode();
        if (block == null) out.putNull("block");
        else out.set("block", block);
        return Result.ok(out);
    }

    private static final java.util.regex.Pattern STATE_PROPERTY =
        java.util.regex.Pattern.compile("[a-z0-9_]{1,32}");

    /** list_block_states: valid properties/values for one block id (no session needed). */
    private Result listBlockStates(JsonNode a) {
        String block = a.path("block").asText("").trim();
        if (block.isEmpty() || block.length() > 256) return Result.err("schema", "block is required (namespaced id)");
        Providers.BlockStates editor = stateEditor;
        if (editor == null) {
            return Result.err("state_unsupported", "adapter does not support block state enumeration");
        }
        ObjectNode desc;
        try {
            desc = editor.describe(block);
        } catch (RuntimeException e) {
            return Result.err("state_unsupported", "block state registry unavailable");
        }
        if (desc == null) return Result.err("unknown_block", "block " + block + " is not a known block");
        return Result.ok(desc);
    }

    /**
     * edit_block_states: id-preserving state patch. The current block is read,
     * the patch is validated against the adapter registry, then merged into the
     * current states and applied as ONE journaled set_block op (one undo).
     */
    private Result editBlockStates(JsonNode a, String who) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        sessions.expireStale(clock.getAsLong());
        JsonNode pos = a.path("pos");
        if (!pos.isArray() || pos.size() != 3) return Result.err("schema", "pos must be [x,y,z]");
        int x = pos.get(0).asInt();
        int y = pos.get(1).asInt();
        int z = pos.get(2).asInt();
        Bounds point = new Bounds(x, y, z, 1, 1, 1);
        if (!sessions.contains(s, point)) return Result.err("out_of_extent", "pos outside session extent");
        if (a.has("merge") && !a.path("merge").asBoolean(true)) {
            return Result.err("schema", "merge=false is not supported; edit_block_states only patches");
        }
        JsonNode patchNode = a.path("states");
        if (!patchNode.isObject() || patchNode.isEmpty()) {
            return Result.err("schema", "states must be a non-empty patch object");
        }
        if (patchNode.size() > STATE_PATCH_MAX_KEYS) {
            return Result.err("schema", "states patch must have <= " + STATE_PATCH_MAX_KEYS + " keys");
        }
        Map<String, String> patch = new LinkedHashMap<>();
        var fields = patchNode.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> e = fields.next();
            String property = e.getKey();
            if (!STATE_PROPERTY.matcher(property).matches()) {
                return Result.err("schema", "invalid state property name: " + property);
            }
            JsonNode v = e.getValue();
            if (v == null || v.isNull() || v.isContainerNode()) {
                return Result.err("schema", "state " + property + " must be a string, number or boolean");
            }
            String value = v.asText();
            if (value.isEmpty() || value.length() > STATE_VALUE_MAX_CHARS) {
                return Result.err("schema", "state " + property + " value must be 1.." + STATE_VALUE_MAX_CHARS + " chars");
            }
            patch.put(property, value);
        }
        Providers.BlockStates editor = stateEditor;
        if (editor == null) {
            return Result.err("state_unsupported", "adapter does not support block state editing");
        }
        ObjectNode current;
        ObjectNode desc;
        try {
            current = editor.read(x, y, z);
            if (current == null) {
                return Result.err("not_editable", "pos " + x + "," + y + "," + z + " is air; nothing to edit");
            }
            String id = current.path("id").asText("");
            if (id.isEmpty()) return Result.err("not_editable", "current block id is unknown");
            if (DeepRead.isAir(id)) return Result.err("not_editable", "pos holds " + id + "; nothing to edit");
            if (DeniedBlocks.blocked(deniedBlocks, id)) {
                return Result.err("not_editable", "block " + id + " is on the denied-blocks list");
            }
            desc = editor.describe(id);
            if (desc == null) {
                return Result.err("not_editable", "adapter cannot enumerate block states for " + id);
            }
            return applyStatePatch(s, who, id, x, y, z, patch, current, desc);
        } catch (RuntimeException e) {
            return Result.err("state_unsupported", "block state registry unavailable");
        }
    }

    /** Validates a patch against a describe reply, merges it, and journals one set_block op. */
    private Result applyStatePatch(SessionRegistry.Session s, String who, String id, int x, int y, int z,
                                   Map<String, String> patch, ObjectNode current, ObjectNode desc) {
        Map<String, Set<String>> allowed = new HashMap<>();
        for (JsonNode p : desc.path("properties")) {
            String name = p.path("name").asText("");
            if (name.isEmpty()) continue;
            Set<String> values = new HashSet<>();
            for (JsonNode v : p.path("values")) values.add(v.asText().toLowerCase(java.util.Locale.ROOT));
            allowed.put(name, values);
        }
        Map<String, String> before = new LinkedHashMap<>();
        JsonNode curStates = current.path("states");
        if (curStates.isObject()) {
            curStates.fields().forEachRemaining(e -> before.put(e.getKey(), e.getValue().asText()));
        }
        Map<String, String> merged = new LinkedHashMap<>(before);
        List<String> changed = new ArrayList<>();
        for (Map.Entry<String, String> e : patch.entrySet()) {
            String property = e.getKey();
            String value = e.getValue().toLowerCase(java.util.Locale.ROOT);
            Set<String> values = allowed.get(property);
            if (values == null) {
                return Result.err("state_invalid",
                    "block=" + id + " property=" + property + " is not a valid state property");
            }
            if (!values.contains(value)) {
                return Result.err("state_invalid",
                    "block=" + id + " property=" + property + " value=" + e.getValue() + " is not allowed");
            }
            if (!value.equals(before.get(property))) changed.add(property);
            merged.put(property, value);
        }
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("session_id", s.id());
        ArrayNode p = payload.putArray("pos");
        p.add(x).add(y).add(z);
        payload.put("block", id);
        ObjectNode states = payload.putObject("states");
        merged.forEach(states::put);
        Result enq = mutate("set_block", payload);
        if (!enq.ok()) return enq;
        long seq = enq.body().path("seq").asLong();
        try {
            stateAudit.accept("state audit: who=" + who + " session=" + s.id() + " pos=" + x + "," + y + "," + z
                + " block=" + id + " changed=" + String.join(",", changed) + " seq=" + seq);
        } catch (RuntimeException ignored) {
            // logging must never break dispatch
        }
        ObjectNode out = MAPPER.createObjectNode();
        ArrayNode posOut = out.putArray("pos");
        posOut.add(x).add(y).add(z);
        out.put("block", id);
        ObjectNode beforeOut = out.putObject("before");
        beforeOut.put("id", id);
        ObjectNode beforeStates = beforeOut.putObject("states");
        before.forEach(beforeStates::put);
        ObjectNode afterOut = out.putObject("after");
        afterOut.put("id", id);
        ObjectNode afterStates = afterOut.putObject("states");
        merged.forEach(afterStates::put);
        ArrayNode changedOut = out.putArray("changed");
        changed.forEach(changedOut::add);
        out.put("seq", seq);
        out.put("ticket_id", enq.body().path("ticket_id").asText());
        return Result.ok(out);
    }

    private Result findBlocks(JsonNode a) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        sessions.expireStale(clock.getAsLong());
        Bounds b = boundsOf(a);
        if (b == null) return Result.err("schema", "box must be {min:[x,y,z],max:[x,y,z]}");
        if (!sessions.contains(s, b)) return Result.err("out_of_extent", "box outside session extent");
        if (b.volume() > SCAN_MAX_CELLS) return Result.err("op_too_large", "find_blocks box too large; split the region");
        JsonNode blocks = a.path("blocks");
        if (!blocks.isArray() || blocks.isEmpty() || blocks.size() > 16) {
            return Result.err("schema", "blocks must be an array of 1..16 block ids");
        }
        List<String> ids = new ArrayList<>();
        for (JsonNode id : blocks) {
            String text = id.asText("");
            if (text.isEmpty()) return Result.err("schema", "blocks must be an array of 1..16 block ids");
            ids.add(text);
        }
        Providers.MapRead reader = mapReader;
        if (reader == null) return Result.err("adapter_unsupported", "adapter does not support find_blocks");
        return Result.ok(reader.findBlocks(b.x(), b.y(), b.z(), b.maxX(), b.maxY(), b.maxZ(), ids));
    }

    private Result getEntities(JsonNode a) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        sessions.expireStale(clock.getAsLong());
        Bounds b;
        if (a.has("box") && !a.get("box").isNull()) {
            b = boundsOf(a);
            if (b == null) return Result.err("schema", "box must be {min:[x,y,z],max:[x,y,z]}");
            if (!sessions.contains(s, b)) return Result.err("out_of_extent", "box outside session extent");
        } else {
            b = s.extent();
        }
        Providers.MapRead reader = mapReader;
        if (reader == null) return Result.err("adapter_unsupported", "adapter does not support get_entities");
        return Result.ok(reader.entities(b.x(), b.y(), b.z(), b.maxX(), b.maxY(), b.maxZ()));
    }

    private static final java.util.regex.Pattern ENTITY_TYPE =
        java.util.regex.Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    /** clear_entities: remove non-player entities in the box by type (default item drops + XP orbs). */
    private Result clearEntities(JsonNode a) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        sessions.expireStale(clock.getAsLong());
        Bounds b;
        if (a.has("box") && !a.get("box").isNull()) {
            b = boundsOf(a);
            if (b == null) return Result.err("schema", "box must be {min:[x,y,z],max:[x,y,z]}");
            if (!sessions.contains(s, b)) return Result.err("out_of_extent", "box outside session extent");
        } else {
            b = s.extent();
        }
        List<String> types = new ArrayList<>();
        JsonNode tn = a.path("types");
        if (!tn.isMissingNode() && !tn.isNull()) {
            if (!tn.isArray() || tn.isEmpty() || tn.size() > 32) {
                return Result.err("schema", "types must be 1..32 namespaced entity ids");
            }
            for (JsonNode n : tn) {
                String t = n.asText("").trim().toLowerCase(java.util.Locale.ROOT);
                if (!ENTITY_TYPE.matcher(t).matches()) {
                    return Result.err("schema", "invalid entity type: " + t);
                }
                types.add(t);
            }
        } else {
            types.add("minecraft:item");
            types.add("minecraft:experience_orb");
        }
        boolean includeNamed = a.path("include_named").asBoolean(false);
        int limit = a.path("limit").asInt(256);
        if (limit < 1 || limit > 512) return Result.err("schema", "limit must be 1..512");
        Providers.EntityClear clearer = entityClear;
        if (clearer == null) return Result.err("entity_clear_unsupported", "adapter does not support clear_entities");
        ObjectNode out = clearer.clear(b.x(), b.y(), b.z(), b.maxX(), b.maxY(), b.maxZ(), types, includeNamed, limit);
        if (out == null) return Result.err("entity_clear_unsupported", "adapter does not support clear_entities");
        return Result.ok(out);
    }

    private Result getBiome(JsonNode a) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        sessions.expireStale(clock.getAsLong());
        Bounds b = boundsOf(a);
        if (b == null) return Result.err("schema", "box must be {min:[x,y,z],max:[x,y,z]}");
        if (!sessions.contains(s, b)) return Result.err("out_of_extent", "box outside session extent");
        if (b.volume() > SCAN_MAX_CELLS) return Result.err("op_too_large", "get_biome box too large; split the region");
        Providers.MapRead reader = mapReader;
        if (reader == null) return Result.err("adapter_unsupported", "adapter does not support get_biome");
        return Result.ok(reader.biome(b.x(), b.y(), b.z(), b.maxX(), b.maxY(), b.maxZ()));
    }

    private record CompiledCells(ArrayNode cells, int skipped, Bounds bbox, String error, String code) {}

    private Result verifyPlan(JsonNode a) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        sessions.expireStale(clock.getAsLong());
        Providers.Deep reader = deepReader;
        if (reader == null) return Result.err("adapter_unsupported", "adapter does not support verify_plan");
        Bounds filter = null;
        if (a.has("box") && !a.get("box").isNull()) {
            filter = boundsOf(a);
            if (filter == null) return Result.err("schema", "box must be {min:[x,y,z],max:[x,y,z]}");
            if (!sessions.contains(s, filter)) return Result.err("out_of_extent", "box outside session extent");
        }
        CompiledCells compiled = compileExpected(a.path("expected"), filter);
        if (compiled.error() != null) return Result.err(compiled.code(), compiled.error());
        if (compiled.bbox() != null && !sessions.contains(s, compiled.bbox())) {
            return Result.err("out_of_extent", "expected cells outside session extent");
        }
        if (compiled.cells().isEmpty()) {
            ObjectNode out = MAPPER.createObjectNode();
            out.put("pass", true);
            out.put("checked", 0);
            out.putArray("mismatches");
            out.put("note", "no expected cells inside box");
            if (compiled.skipped() > 0) out.put("skipped_outside_box", compiled.skipped());
            return Result.ok(out);
        }
        ObjectNode out = reader.verify(compiled.cells());
        JsonNode mismatches = out.path("mismatches");
        if (mismatches.isArray() && mismatches.size() > DeepRead.MISMATCH_LIMIT) {
            ArrayNode trimmed = MAPPER.createArrayNode();
            for (int i = 0; i < DeepRead.MISMATCH_LIMIT; i++) trimmed.add(mismatches.get(i));
            out.set("mismatches", trimmed);
            out.put("truncated", true);
        }
        if (compiled.skipped() > 0) out.put("skipped_outside_box", compiled.skipped());
        return Result.ok(out);
    }

    /** Expands expected ops (set_block/fill_box/wall_run/floor_slab) or cells; overlap = last wins. */
    private CompiledCells compileExpected(JsonNode expected, Bounds filter) {
        Map<String, ObjectNode> cells = new LinkedHashMap<>();
        JsonNode ops = expected.isArray() ? expected : expected.path("ops");
        if (expected.isArray() || expected.has("ops")) {
            if (!ops.isArray() || ops.isEmpty() || ops.size() > BATCH_MAX_OPS) {
                return new CompiledCells(null, 0, null, "expected ops must be an array of 1.." + BATCH_MAX_OPS, "schema");
            }
            for (JsonNode entry : ops) {
                String op = entry.path("op").asText("");
                if (op.equals("set_block")) {
                    JsonNode pos = entry.path("pos");
                    if (!pos.isArray() || pos.size() != 3) return new CompiledCells(null, 0, null, "set_block pos must be [x,y,z]", "schema");
                    String err = putCell(cells, pos.get(0).asInt(), pos.get(1).asInt(), pos.get(2).asInt(),
                        entry.path("block").asText(""));
                    if (err != null) return new CompiledCells(null, 0, null, err, "schema");
                } else if (op.equals("fill_box") || op.equals("wall_run") || op.equals("floor_slab")) {
                    List<JsonNode> fills = new ArrayList<>();
                    if (op.equals("fill_box")) {
                        fills.add(entry);
                    } else {
                        List<ObjectNode> compiled = new ArrayList<>();
                        String err = compileSugar(op, entry, "", compiled);
                        if (err != null) return new CompiledCells(null, 0, null, err, "schema");
                        fills.addAll(compiled);
                    }
                    for (JsonNode fill : fills) {
                        String block = fill.path("block").asText("");
                        if (block.isEmpty()) return new CompiledCells(null, 0, null, "block is required", "schema");
                        Bounds b = boundsOfObject(fill.path("box"));
                        if (b == null) return new CompiledCells(null, 0, null, "box must be {min:[x,y,z],max:[x,y,z]}", "schema");
                        List<int[]> holes = holeRanges(fill.path("holes"));
                        for (int x = b.x(); x <= b.maxX(); x++) {
                            for (int y = b.y(); y <= b.maxY(); y++) {
                                for (int z = b.z(); z <= b.maxZ(); z++) {
                                    if (inRanges(x, y, z, holes)) continue;
                                    cells.put(x + "," + y + "," + z, cellJson(x, y, z, block));
                                    if (cells.size() > VERIFY_MAX_CELLS) {
                                        return new CompiledCells(null, 0, null, "expected expands to too many cells; limit the plan or pass box", "op_too_large");
                                    }
                                }
                            }
                        }
                    }
                } else {
                    return new CompiledCells(null, 0, null, "unsupported op in expected: " + op, "schema");
                }
                if (cells.size() > VERIFY_MAX_CELLS) {
                    return new CompiledCells(null, 0, null, "expected expands to too many cells; limit the plan or pass box", "op_too_large");
                }
            }
        } else if (expected.has("cells")) {
            JsonNode arr = expected.path("cells");
            if (!arr.isArray() || arr.isEmpty()) return new CompiledCells(null, 0, null, "cells must be a non-empty array", "schema");
            for (JsonNode c : arr) {
                JsonNode pos = c.path("pos");
                if (!pos.isArray() || pos.size() != 3) return new CompiledCells(null, 0, null, "cell pos must be [x,y,z]", "schema");
                String err = putCell(cells, pos.get(0).asInt(), pos.get(1).asInt(), pos.get(2).asInt(),
                    c.path("block").asText(""));
                if (err != null) return new CompiledCells(null, 0, null, err, "schema");
                if (cells.size() > VERIFY_MAX_CELLS) {
                    return new CompiledCells(null, 0, null, "too many expected cells", "op_too_large");
                }
            }
        } else {
            return new CompiledCells(null, 0, null, "expected must be ops[] or {cells:[...]}", "schema");
        }
        int bx0 = Integer.MAX_VALUE;
        int by0 = Integer.MAX_VALUE;
        int bz0 = Integer.MAX_VALUE;
        int bx1 = Integer.MIN_VALUE;
        int by1 = Integer.MIN_VALUE;
        int bz1 = Integer.MIN_VALUE;
        for (ObjectNode cell : cells.values()) {
            JsonNode pos = cell.path("pos");
            int x = pos.get(0).asInt();
            int y = pos.get(1).asInt();
            int z = pos.get(2).asInt();
            bx0 = Math.min(bx0, x);
            by0 = Math.min(by0, y);
            bz0 = Math.min(bz0, z);
            bx1 = Math.max(bx1, x);
            by1 = Math.max(by1, y);
            bz1 = Math.max(bz1, z);
        }
        Bounds bbox = cells.isEmpty() ? null : Bounds.ofCorners(bx0, by0, bz0, bx1, by1, bz1);
        ArrayNode out = MAPPER.createArrayNode();
        int skipped = 0;
        for (ObjectNode cell : cells.values()) {
            JsonNode pos = cell.path("pos");
            if (filter != null && !containsPoint(filter, pos.get(0).asInt(), pos.get(1).asInt(), pos.get(2).asInt())) {
                skipped++;
                continue;
            }
            out.add(cell);
        }
        return new CompiledCells(out, skipped, bbox, null, null);
    }

    private static String putCell(Map<String, ObjectNode> cells, int x, int y, int z, String block) {
        if (block == null || block.isEmpty()) return "cell block is required";
        cells.put(x + "," + y + "," + z, cellJson(x, y, z, block));
        return null;
    }

    private static ObjectNode cellJson(int x, int y, int z, String block) {
        ObjectNode cell = MAPPER.createObjectNode();
        ArrayNode pos = cell.putArray("pos");
        pos.add(x).add(y).add(z);
        cell.put("block", block);
        return cell;
    }

    private static boolean containsPoint(Bounds b, int x, int y, int z) {
        return x >= b.x() && x <= b.maxX() && y >= b.y() && y <= b.maxY() && z >= b.z() && z <= b.maxZ();
    }

    /** Hole boxes as {minX,minY,minZ,maxX,maxY,maxZ} for expected-cell expansion. */
    private static List<int[]> holeRanges(JsonNode holes) {
        List<int[]> out = new ArrayList<>();
        if (holes == null || !holes.isArray()) return out;
        for (JsonNode h : holes) {
            JsonNode mn = h.path("min");
            JsonNode mx = h.path("max");
            if (!mn.isArray() || mn.size() != 3 || !mx.isArray() || mx.size() != 3) continue;
            out.add(new int[]{mn.get(0).asInt(), mn.get(1).asInt(), mn.get(2).asInt(),
                mx.get(0).asInt(), mx.get(1).asInt(), mx.get(2).asInt()});
        }
        return out;
    }

    private static boolean inRanges(int x, int y, int z, List<int[]> ranges) {
        for (int[] r : ranges) {
            if (x >= r[0] && x <= r[3] && y >= r[1] && y <= r[4] && z >= r[2] && z <= r[5]) return true;
        }
        return false;
    }

    private static Bounds boundsOfObject(JsonNode box) {
        if (box == null || !box.isObject()) return null;
        JsonNode min = box.path("min");
        JsonNode max = box.path("max");
        if (!min.isArray() || min.size() != 3 || !max.isArray() || max.size() != 3) return null;
        return Bounds.ofCorners(min.get(0).asInt(), min.get(1).asInt(), min.get(2).asInt(),
            max.get(0).asInt(), max.get(1).asInt(), max.get(2).asInt());
    }

    private Result getHeightmap(JsonNode a, boolean captureView) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        List<String> lines = heightmap.heightmap(s);
        Bounds region = a.has("region") ? boundsOfObject(a.get("region")) : null;
        if (region != null) {
            if (!sessions.contains(s, region)) return Result.err("out_of_extent", "region outside session extent");
            lines = cropHeightmap(lines, s.extent(), region);
        }
        ObjectNode out = MAPPER.createObjectNode();
        ArrayNode arr = out.putArray("lines");
        lines.forEach(arr::add);
        if (captureView) {
            String mode = a.path("mode").asText("heightmap");
            if (mode.equals("topdown_png")) {
                int maxSize = mcai.core.mcp.TopdownPng.DEFAULT_MAX_SIZE;
                JsonNode ms = a.path("max_size");
                if (!ms.isMissingNode() && !ms.isNull()) {
                    if (!ms.isIntegralNumber()
                        || ms.asInt() < mcai.core.mcp.TopdownPng.MIN_MAX_SIZE
                        || ms.asInt() > mcai.core.mcp.TopdownPng.MAX_MAX_SIZE) {
                        return Result.err("schema", "max_size must be an integer in "
                            + mcai.core.mcp.TopdownPng.MIN_MAX_SIZE + ".." + mcai.core.mcp.TopdownPng.MAX_MAX_SIZE);
                    }
                    maxSize = ms.asInt();
                }
                try {
                    mcai.core.mcp.TopdownPng.Rendered rendered = mcai.core.mcp.TopdownPng.render(lines, maxSize);
                    int cols = lines.isEmpty() ? 0 : lines.get(0).length() / 2;
                    out.put("mode", "topdown_png");
                    out.put("png_base64", rendered.base64());
                    out.put("width", rendered.width());
                    out.put("height", rendered.height());
                    out.put("rows", lines.size());
                    out.put("cols", cols);
                    out.put("scale", cols == 0 ? 0.0 : rendered.width() / (double) cols);
                    out.put("max_size", maxSize);
                    out.put("downsampled", rendered.downsampled());
                    out.put("note", "height-shaded preview rendered from the heightmap; material colours are not yet included. "
                        + "Image is capped to max_size px on its longest side (nearest-neighbour downsample); "
                        + "prefer get_heightmap or scan_region for large zones");
                } catch (java.io.IOException e) {
                    out.put("mode", "topdown_png");
                    out.put("fallback", "topdown_png render failed: " + e.getMessage());
                }
            } else {
                out.put("mode", mode.equals("ir") ? "ir" : "heightmap");
            }
        }
        return Result.ok(out);
    }

    /** Crop full-extent heightmap lines (2 chars per cell, rows=dz, cols=dx) to a region. */
    private static List<String> cropHeightmap(List<String> lines, Bounds extent, Bounds region) {
        int x0 = region.x() - extent.x();
        int z0 = region.z() - extent.z();
        List<String> out = new ArrayList<>(region.dz());
        for (int z = 0; z < region.dz(); z++) {
            int row = z0 + z;
            if (row < 0 || row >= lines.size()) {
                out.add("");
                continue;
            }
            String line = lines.get(row);
            int start = x0 * 2;
            int end = Math.min(line.length(), (x0 + region.dx()) * 2);
            out.add(start >= 0 && start <= line.length() && end >= start ? line.substring(start, end) : "");
        }
        return out;
    }

    private Result queueControl(JsonNode a) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        String action = a.path("action").asText("");
        if (!action.equals("pause") && !action.equals("resume") && !action.equals("cancel")) {
            return Result.err("schema", "action must be pause|resume|cancel");
        }
        switch (action) {
            case "pause" -> journal.pause(s.id());
            case "resume" -> {
                journal.resume(s.id());
                drainer.kick(s.id());
            }
            default -> {
                journal.cancelAll(s.id());
                journal.resume(s.id());
            }
        }
        return Result.ok(MAPPER.createObjectNode().put("state", action));
    }

    private Result listTemplates() {
        ObjectNode out = MAPPER.createObjectNode();
        ArrayNode arr = out.putArray("templates");
        templates.forEach(arr::add);
        ArrayNode builtins = out.putArray("builtin");
        builtinTemplates.forEach(builtins::add);
        return Result.ok(out);
    }

    private Result mutate(String tool, JsonNode a) {
        return mutate(tool, a, true);
    }

    private Result mutate(String tool, JsonNode a, boolean kick) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        sessions.expireStale(clock.getAsLong());

        String placed = placedBlockId(tool, a);
        if (DeniedBlocks.blocked(deniedBlocks, placed)) {
            return Result.err("denied_block", "block " + placed + " is on the denied-blocks list");
        }

        if (tool.equals("wall_run") || tool.equals("floor_slab")) {
            List<ObjectNode> compiled = new ArrayList<>();
            String err = compileSugar(tool, a, s.id(), compiled);
            if (err != null) return Result.err("schema", err);
            if (compiled.size() == 1) return mutate("fill_box", compiled.get(0), kick);
            long first = 0;
            long last = 0;
            for (ObjectNode payload : compiled) {
                Result r = mutate("fill_box", payload, false);
                if (!r.ok()) {
                    if (kick) drainer.kick(s.id());
                    return r;
                }
                long seq = r.body().path("seq").asLong();
                long seqEnd = r.body().path("seq_end").asLong(seq);
                if (first == 0) first = seq;
                last = seqEnd;
            }
            if (kick) drainer.kick(s.id());
            ObjectNode out = MAPPER.createObjectNode();
            out.put("ticket_id", s.id() + ":" + first);
            out.put("seq", first);
            out.put("seq_end", last);
            out.put("segments", compiled.size());
            return Result.ok(out);
        }

        if (tool.equals("move_region")) return moveRegion(s, a, kick);

        Bounds box = boundsOf(a);
        if (box != null && !sessions.contains(s, box)) {
            return Result.err("out_of_extent", "box outside session extent");
        }
        if (box != null && box.volume() > bulkOpsPerCall) {
            return Result.err("op_too_large", "op too large; split the call");
        }
        if (tool.equals("clone_region") && box != null) {
            Bounds dst = dstBounds(a, box);
            if (dst == null || !sessions.contains(s, dst)) {
                return Result.err("out_of_extent", "dst outside session extent");
            }
        }
        if (tool.equals("paste_clipboard")) {
            int rotation = a.path("rotation").asInt(0);
            if (rotation != 0 && rotation != 90 && rotation != 180 && rotation != 270) {
                return Result.err("schema", "rotation must be 0|90|180|270");
            }
            String mirror = a.path("mirror").asText("none");
            if (!mirror.equals("none") && !mirror.equals("x") && !mirror.equals("z")) {
                return Result.err("schema", "mirror must be none|x|z");
            }
            JsonNode anchor = a.path("anchor");
            if (!anchor.isArray() || anchor.size() != 3) return Result.err("schema", "anchor must be [x,y,z]");
            Bounds point = new Bounds(anchor.get(0).asInt(), anchor.get(1).asInt(), anchor.get(2).asInt(), 1, 1, 1);
            if (!sessions.contains(s, point)) return Result.err("out_of_extent", "anchor outside session extent");
        }
        if (tool.equals("fill_box")) {
            String holeErr = validateHoles(a, box);
            if (holeErr != null) return Result.err("schema", holeErr);
        }
        if (tool.equals("set_block")) {
            int used = fineEditUsed.getOrDefault(s.id(), 0);
            if (used >= fineEditMaxCalls) return Result.err("fine_edit_quota", "fine-edit quota exhausted; use bulk tools");
            fineEditUsed.put(s.id(), used + 1);
        }
        if (tool.equals("paste_template")) {
            String name = a.path("template").asText("");
            if (!templates.contains(name)) return Result.err("unknown_template", "unknown template");
        }
        if (ENTITY_TOOLS.contains(tool)) {
            JsonNode pos = a.path("pos");
            if (!pos.isArray() || pos.size() != 3) return Result.err("schema", "pos must be [x,y,z]");
            Bounds point = new Bounds(pos.get(0).asInt(), pos.get(1).asInt(), pos.get(2).asInt(), 1, 1, 1);
            if (!sessions.contains(s, point)) return Result.err("out_of_extent", "pos outside session extent");
            if (tool.equals("summon_mob") && a.path("type").asText("").isEmpty()) {
                return Result.err("schema", "type required");
            }
            if (tool.equals("spawn_display")) {
                String kind = a.path("kind").asText("");
                if (!kind.equals("item") && !kind.equals("block") && !kind.equals("text")) {
                    return Result.err("schema", "kind must be item|block|text");
                }
                if (kind.equals("item") && a.path("item").asText("").isEmpty()) {
                    return Result.err("schema", "kind=item requires item");
                }
                if (kind.equals("block") && a.path("block").asText("").isEmpty()) {
                    return Result.err("schema", "kind=block requires block");
                }
                if (kind.equals("text") && a.path("text").asText("").isEmpty()) {
                    return Result.err("schema", "kind=text requires text");
                }
            }
        }
        if (tool.equals("save_template")) {
            String name = a.path("name").asText("");
            if (!name.matches("[a-z0-9_-]+")) return Result.err("schema", "invalid template name");
            JsonNode region = a.path("region");
            long saveVolume = region.path("min").isArray()
                ? Bounds.ofCorners(region.path("min").get(0).asInt(), region.path("min").get(1).asInt(),
                    region.path("min").get(2).asInt(), region.path("max").get(0).asInt(),
                    region.path("max").get(1).asInt(), region.path("max").get(2).asInt()).volume()
                : 0;
            if (saveVolume > SAVE_TEMPLATE_MAX_BLOCKS) {
                return Result.err("op_too_large", "save region too large; modules <= " + SAVE_TEMPLATE_MAX_BLOCKS + " blocks");
            }
            templates.add(name);
        }
        boolean chunkable = tool.equals("fill_box") || tool.equals("replace_blocks") || tool.equals("clone_region");
        if (chunkable && box != null && box.volume() > CHUNK_BLOCKS) {
            List<JsonNode> payloads = chunkPayloads(tool, a, box);
            long first = 0;
            long last = 0;
            for (JsonNode payload : payloads) {
                OpJournal.JOp chunk = journal.enqueue(s.id(), tool, payload);
                if (first == 0) first = chunk.seq();
                last = chunk.seq();
            }
            if (kick) drainer.kick(s.id());
            ObjectNode out = MAPPER.createObjectNode();
            out.put("ticket_id", s.id() + ":" + first);
            out.put("seq", first);
            out.put("seq_end", last);
            out.put("chunks", payloads.size());
            out.put("blocks", box.volume());
            return Result.ok(out);
        }
        JsonNode payload = a;
        if (tool.equals("paste_clipboard")) {
            ObjectNode withExtent = a.deepCopy();
            withExtent.set("extent", extentNode(s));
            payload = withExtent;
        }
        OpJournal.JOp op = journal.enqueue(s.id(), tool, payload);
        if (kick) drainer.kick(s.id());
        ObjectNode out = MAPPER.createObjectNode();
        out.put("ticket_id", s.id() + ":" + op.seq());
        out.put("seq", op.seq());
        return Result.ok(out);
    }

    /**
     * apply_ops: validate and journal each inner world op in order (one journal
     * entry per op so undo_last still reverts step by step). At the first failing
     * op the batch stops; earlier ops stay queued and the reply reports
     * {executed, error_index, error, remaining}.
     */
    private Result applyOps(JsonNode a) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        sessions.expireStale(clock.getAsLong());
        JsonNode ops = a.path("ops");
        if (!ops.isArray() || ops.size() < 1 || ops.size() > BATCH_MAX_OPS) {
            return Result.err("schema", "ops must be an array of 1.." + BATCH_MAX_OPS + " entries");
        }
        int total = ops.size();
        long first = 0;
        long last = 0;
        for (int i = 0; i < total; i++) {
            JsonNode o = ops.get(i);
            String opName = o.path("op").asText("");
            Result r = BATCH_OPS.contains(opName)
                ? mutate(opName, opArgs(s.id(), o), false)
                : Result.err("schema", "unsupported batch op: " + opName);
            if (!r.ok()) {
                drainer.kick(s.id());
                ObjectNode out = MAPPER.createObjectNode();
                out.put("executed", i);
                out.put("error_index", i);
                out.put("error", r.error());
                out.put("code", r.code());
                out.put("remaining", total - i - 1);
                if (first != 0) out.put("seq", first).put("seq_end", last);
                return Result.ok(out);
            }
            long seq = r.body().path("seq").asLong();
            long seqEnd = r.body().path("seq_end").asLong(seq);
            if (first == 0) first = seq;
            last = seqEnd;
        }
        drainer.kick(s.id());
        ObjectNode out = MAPPER.createObjectNode();
        out.put("ticket_id", s.id() + ":" + first);
        out.put("executed", total);
        out.put("remaining", 0);
        out.put("seq", first);
        out.put("seq_end", last);
        return Result.ok(out);
    }

    /** Stable machine code + message for an online-requester check. */
    private String validateRequester(String name) {
        if (name == null || !REQUESTER_NAME.matcher(name).matches()) return "requester_unknown";
        for (Map<String, Object> row : playerProvider.players()) {
            Object candidate = row.get("name");
            if (candidate != null && candidate.toString().equalsIgnoreCase(name)) return null;
        }
        return "requester_offline";
    }

    private static Result requesterError(String code, String name) {
        if ("requester_unknown".equals(code)) {
            return Result.err(code, "requester must be an online player name (1..32 [A-Za-z0-9_])");
        }
        return Result.err(code, "requester " + name + " is not online on this adapter; ask the owner for an online player name");
    }

    private void planAudit(String line) {
        try {
            planAudit.accept(line);
        } catch (RuntimeException ignored) {
            // logging must never break dispatch
        }
    }

    /** Validates one ops batch shape (1..256 supported batch ops); null on success. */
    private static String validateBatch(JsonNode batch) {
        if (!batch.isArray() || batch.isEmpty() || batch.size() > PlanRegistry.MAX_OPS_PER_BATCH) {
            return "each ops batch must be an array of 1.." + PlanRegistry.MAX_OPS_PER_BATCH + " ops";
        }
        for (JsonNode entry : batch) {
            if (!entry.isObject()) return "each batch op must be an object with an op field";
            String opName = entry.path("op").asText("");
            if (!BATCH_OPS.contains(opName)) return "unsupported batch op: " + opName;
        }
        return null;
    }

    /**
     * submit_plan: askeverytime stores a pending plan and prompts the requester;
     * autoapprove/fullaccess execute immediately (ops batches first, then
     * actions). Plans are the only way to mutate outside fullaccess.
     */
    private Result submitPlan(JsonNode a) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        sessions.expireStale(clock.getAsLong());
        String summary = a.path("summary").asText("");
        if (summary.isEmpty() || summary.length() > PlanRegistry.MAX_SUMMARY) {
            return Result.err("schema", "summary must be 1.." + PlanRegistry.MAX_SUMMARY + " chars");
        }
        String requester = a.path("requester").asText("").trim();
        if (requester.isEmpty()) requester = sessionRequesters.getOrDefault(s.id(), "");
        if (!requester.isEmpty()) {
            String err = validateRequester(requester);
            if (err != null) return requesterError(err, requester);
        }

        JsonNode ops = a.get("ops");
        JsonNode batchesNode = a.get("ops_batches");
        if (ops != null && !ops.isNull() && batchesNode != null && !batchesNode.isNull()) {
            return Result.err("schema", "use ops or ops_batches, not both");
        }
        List<JsonNode> batches = new ArrayList<>();
        if (ops != null && !ops.isNull()) {
            String err = validateBatch(ops);
            if (err != null) return Result.err("schema", err);
            batches.add(ops.deepCopy());
        } else if (batchesNode != null && !batchesNode.isNull()) {
            if (!batchesNode.isArray() || batchesNode.isEmpty() || batchesNode.size() > PlanRegistry.MAX_BATCHES) {
                return Result.err("schema", "ops_batches must be an array of 1.." + PlanRegistry.MAX_BATCHES + " batches");
            }
            for (JsonNode batch : batchesNode) {
                String err = validateBatch(batch);
                if (err != null) return Result.err("schema", err);
                batches.add(batch.deepCopy());
            }
        }

        JsonNode actionsNode = a.get("actions");
        List<PlanRegistry.ActionCall> actions = new ArrayList<>();
        if (actionsNode != null && !actionsNode.isNull()) {
            if (!actionsNode.isArray() || actionsNode.isEmpty() || actionsNode.size() > PlanRegistry.MAX_ACTIONS) {
                return Result.err("schema", "actions must be an array of 1.." + PlanRegistry.MAX_ACTIONS + " typed calls");
            }
            for (int i = 0; i < actionsNode.size(); i++) {
                JsonNode call = actionsNode.get(i);
                String tool = call.path("tool").asText("");
                if (!ACTION_TOOLS.contains(tool)) {
                    return Result.err("schema", "actions[" + i + "] unknown action tool: " + tool);
                }
                JsonNode args = call.path("args");
                if (!args.isObject()) return Result.err("schema", "actions[" + i + "] args must be an object");
                String err = Actions.validate(tool, args);
                if (err != null) return Result.err("schema", "actions[" + i + "] " + err);
                actions.add(new PlanRegistry.ActionCall(tool, (ObjectNode) args.deepCopy()));
            }
        }
        JsonNode nbtNode = a.get("nbt");
        List<NbtOps.Write> nbtWrites = new ArrayList<>();
        if (nbtNode != null && !nbtNode.isNull()) {
            if (!nbtNode.isArray() || nbtNode.isEmpty() || nbtNode.size() > PlanRegistry.MAX_NBT_WRITES) {
                return Result.err("schema", "nbt must be an array of 1.." + PlanRegistry.MAX_NBT_WRITES + " writes");
            }
            for (int i = 0; i < nbtNode.size(); i++) {
                JsonNode call = nbtNode.get(i);
                String snbt = call.path("nbt").asText("");
                try {
                    NbtOps.Target t = NbtOps.target(call);
                    NbtOps.validate(snbt);
                    requireInExtent(s, t);
                    String alwaysDenied = NbtOps.deniedKeyViolation(snbt);
                    if (alwaysDenied != null) {
                        return Result.err("denied_nbt", "nbt[" + i + "] " + alwaysDenied);
                    }
                    String violation = NbtOps.allowlistViolation(snbt);
                    if (violation != null) {
                        return Result.err("denied_nbt", "nbt[" + i + "] " + violation);
                    }
                    nbtWrites.add(new NbtOps.Write(t, snbt, call.path("merge").asBoolean(true)));
                } catch (NbtOps.NbtError e) {
                    return Result.err(e.code(), "nbt[" + i + "] " + e.getMessage());
                }
            }
        }

        if (batches.isEmpty() && actions.isEmpty() && nbtWrites.isEmpty()) {
            return Result.err("schema", "plan must include ops, ops_batches, nbt or actions");
        }
        if (accessMode == AccessMode.ASK_EVERY_TIME && requester.isEmpty()) {
            return Result.err("requester_required",
                "access mode askeverytime requires requester (online player name) or session_start(requester)");
        }

        long now = clock.getAsLong();
        PlanRegistry.Plan plan;
        try {
            plan = plans.create(s.id(), requester, summary, batches, actions, nbtWrites, now);
        } catch (PlanRegistry.PlanException e) {
            return Result.err(e.code(), e.getMessage());
        }
        int opsTotal = plan.opsTotal();
        planAudit("plan audit: submit plan=" + plan.id() + " session=" + s.id() + " requester="
            + (requester.isEmpty() ? "-" : requester) + " mode=" + accessMode.id() + " ops=" + opsTotal
            + " batches=" + batches.size() + " actions=" + actions.size() + " nbt=" + nbtWrites.size());

        if (accessMode == AccessMode.ASK_EVERY_TIME) {
            boolean promptSent = false;
            Providers.PlanPrompt prompt = planPrompt;
            if (prompt != null) {
                try {
                    promptSent = prompt.prompt(requester, plan.id(), summary, batches.size(), actions.size(),
                        PlanRegistry.TTL_MS / 1000);
                } catch (RuntimeException ignored) {
                    // prompt delivery must not fail the plan; the command path still works
                }
            }
            ObjectNode out = MAPPER.createObjectNode();
            out.put("plan_id", plan.id());
            out.put("status", PlanRegistry.Status.PENDING.id());
            out.put("requester", requester);
            out.put("expires_in_s", PlanRegistry.TTL_MS / 1000);
            out.put("ops_total", opsTotal);
            out.put("batches", batches.size());
            out.put("actions_total", actions.size());
            if (!nbtWrites.isEmpty()) out.put("nbt_total", nbtWrites.size());
            out.put("prompt_sent", promptSent);
            return Result.ok(out);
        }
        return Result.ok(executePlan(plan, "plan:" + plan.id()));
    }

    /** plan_status: bounded view (status + counters + first error), never echoes payloads. */
    private Result planStatus(JsonNode a) {
        String planId = a.path("plan_id").asText("");
        if (planId.isEmpty() || planId.length() > 64) return Result.err("schema", "plan_id is required");
        PlanRegistry.Plan plan = plans.get(planId, clock.getAsLong());
        if (plan == null) return Result.err("plan_not_found", "unknown plan: " + planId);
        if (plan.consumeExpiryNotice()) {
            planAudit("plan audit: expire plan=" + plan.id() + " session=" + plan.sessionId());
        }
        return Result.ok(planView(plan, clock.getAsLong()));
    }

    private ObjectNode planView(PlanRegistry.Plan plan, long now) {
        ObjectNode out = MAPPER.createObjectNode();
        out.put("plan_id", plan.id());
        out.put("status", plan.status().id());
        if (!plan.requester().isEmpty()) out.put("requester", plan.requester());
        out.put("summary", plan.summary().length() > 200 ? plan.summary().substring(0, 200) : plan.summary());
        out.put("ops_total", plan.opsTotal());
        out.put("batches", plan.batches());
        out.put("executed", plan.executed());
        out.put("remaining", plan.remaining());
        out.put("actions_total", plan.actionsTotal());
        out.put("actions_executed", plan.actionsExecuted());
        if (plan.status() == PlanRegistry.Status.PENDING) {
            out.put("expires_in_s", Math.max(0, (plan.expiresAt() - now) / 1000));
        }
        if (plan.errorIndex() >= 0) out.put("error_index", plan.errorIndex());
        if (plan.firstError() != null) out.put("first_error", plan.firstError());
        if (plan.nbtTotal() > 0) {
            out.put("nbt_total", plan.nbtTotal());
            out.put("nbt_executed", plan.nbtExecuted());
        }
        return out;
    }

    private Result nbtUnsupported() {
        return Result.err("nbt_unsupported", "adapter does not support NBT access (requires NMS reflection)");
    }

    /** Rejects a target that falls outside the session extent (uuid targets resolve adapter-side). */
    private void requireInExtent(SessionRegistry.Session s, NbtOps.Target t) {
        if (t.uuid() != null) return;
        Bounds point = new Bounds(t.x(), t.y(), t.z(), 1, 1, 1);
        if (!sessions.contains(s, point)) throw new NbtOps.NbtError("out_of_extent", "target outside session extent");
    }

    /** get_nbt: read-only SNBT for one entity/block entity inside the session extent. */
    private Result getNbt(JsonNode a) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        sessions.expireStale(clock.getAsLong());
        Providers.Nbt provider = nbt;
        if (provider == null) return nbtUnsupported();
        NbtOps.Target t;
        try {
            t = NbtOps.target(a);
            requireInExtent(s, t);
            ObjectNode out = provider.read(t, a.path("path").asText(""), s);
            return Result.ok(out);
        } catch (NbtOps.NbtError e) {
            return Result.err(e.code(), e.getMessage());
        } catch (RuntimeException e) {
            return Result.err("nbt_failed", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    /** set_nbt (fullaccess): validate caps/depth/deny, then write; merge default, replace fullaccess only. */
    private Result setNbt(JsonNode a) {
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        sessions.expireStale(clock.getAsLong());
        Providers.Nbt provider = nbt;
        if (provider == null) return nbtUnsupported();
        String snbt = a.path("nbt").asText("");
        NbtOps.Target t;
        try {
            t = NbtOps.target(a);
            NbtOps.validate(snbt);
            requireInExtent(s, t);
            String denied = NbtOps.deniedKeyViolation(snbt);
            if (denied != null) return Result.err("denied_nbt", denied);
        } catch (NbtOps.NbtError e) {
            return Result.err(e.code(), e.getMessage());
        }
        NbtOps.Write write = new NbtOps.Write(t, snbt, a.path("merge").asBoolean(true));
        Result r = executeNbtWrite(provider, write, s);
        nbtAudit(write, r.ok() ? "ok" : "error(" + r.code() + ")", "direct");
        return r;
    }

    /** Runs one validated NBT write; deny-list/allowlist already enforced by the caller. */
    private Result executeNbtWrite(Providers.Nbt provider, NbtOps.Write write, SessionRegistry.Session s) {
        try {
            ObjectNode out = provider.write(write.target(), write.snbt(), write.merge(), s);
            if (out != null && !out.has("target")) out.put("target", write.target().kind());
            if (out != null && !out.has("merge")) out.put("merge", write.merge());
            return Result.ok(out == null ? MAPPER.createObjectNode() : out);
        } catch (NbtOps.NbtError e) {
            return Result.err(e.code(), e.getMessage());
        } catch (RuntimeException e) {
            return Result.err("nbt_failed", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    /** Audit line for NBT writes: target/size/hash only, never contents. */
    private void nbtAudit(NbtOps.Write write, String result, String who) {
        String line = "nbt audit: who=" + who + " "
            + NbtOps.summarize(write.target(), NbtOps.bytes(write.snbt()), NbtOps.hash(write.snbt()), write.merge())
            + " result=" + result;
        try {
            planAudit.accept(line);
        } catch (RuntimeException ignored) {
            // logging must never break dispatch
        }
    }

    /** Server-side plan execution: ops batches in order, then NBT writes, then actions; stops at the first error. */
    private ObjectNode executePlan(PlanRegistry.Plan plan, String who) {
        long now = clock.getAsLong();
        plans.approve(plan, now);
        int executed = 0;
        int nbtDone = 0;
        int actionsDone = 0;
        for (JsonNode batch : plan.opsBatches()) {
            ObjectNode batchArgs = MAPPER.createObjectNode();
            batchArgs.put("session_id", plan.sessionId());
            batchArgs.set("ops", batch);
            ToolRouter.Result r = applyOps(batchArgs);
            if (!r.ok()) {
                return finishFailed(plan, executed, nbtDone, actionsDone, -1, r.code() + ": " + r.error());
            }
            JsonNode body = r.body();
            executed += body.path("executed").asInt(0);
            if (body.has("error_index")) {
                String code = body.path("code").asText("error");
                String error = body.path("error").asText("batch failed");
                int absolute = executed - body.path("executed").asInt(0) + body.path("error_index").asInt();
                return finishFailed(plan, executed, nbtDone, actionsDone, absolute,
                    "op[" + absolute + "] " + code + ": " + error);
            }
        }
        if (!plan.nbtWrites().isEmpty()) {
            Providers.Nbt provider = nbt;
            if (provider == null) {
                return finishFailed(plan, executed, nbtDone, actionsDone, -1, "nbt_unsupported: adapter has no NBT access");
            }
            SessionRegistry.Session s;
            try {
                s = sessions.get(plan.sessionId());
            } catch (RuntimeException e) {
                s = null;
            }
            if (s == null || !"active".equals(s.state())) {
                return finishFailed(plan, executed, nbtDone, actionsDone, -1, "session_inactive: session is not active");
            }
            for (int i = 0; i < plan.nbtWrites().size(); i++) {
                NbtOps.Write write = plan.nbtWrites().get(i);
                ToolRouter.Result r = executeNbtWrite(provider, write, s);
                nbtAudit(write, r.ok() ? "ok" : "error(" + r.code() + ")", who);
                if (!r.ok()) {
                    return finishFailed(plan, executed, nbtDone, actionsDone, -1,
                        "nbt[" + i + "] " + r.code() + ": " + r.error());
                }
                nbtDone++;
            }
        }
        for (int i = 0; i < plan.actions().size(); i++) {
            PlanRegistry.ActionCall call = plan.actions().get(i);
            ToolRouter.Result r = action(call.tool(), call.args(), who);
            if (!r.ok()) {
                return finishFailed(plan, executed, nbtDone, actionsDone, -1,
                    "action[" + i + "] " + r.code() + ": " + r.error());
            }
            actionsDone++;
        }
        plans.executed(plan, executed, nbtDone, actionsDone, clock.getAsLong());
        planAudit("plan audit: executed plan=" + plan.id() + " ops=" + executed + " nbt=" + nbtDone
            + " actions=" + actionsDone);
        return planView(plan, clock.getAsLong());
    }

    private ObjectNode finishFailed(PlanRegistry.Plan plan, int executed, int nbtDone, int actionsDone,
                                    int errorIndex, String error) {
        String bounded = error.length() > 300 ? error.substring(0, 300) : error;
        plans.failed(plan, executed, nbtDone, actionsDone, errorIndex, bounded, clock.getAsLong());
        planAudit("plan audit: failed plan=" + plan.id() + " executed=" + executed + " remaining="
            + (plan.opsTotal() - executed) + " error=" + bounded);
        return planView(plan, clock.getAsLong());
    }

    /** Command path: approve and execute a stored pending plan (requester or op only). */
    public Result approvePlan(String planId, String actor, boolean op) {
        long now = clock.getAsLong();
        PlanRegistry.Plan plan;
        try {
            plan = plans.requirePending(planId, actor, op, now);
        } catch (PlanRegistry.PlanException e) {
            return Result.err(e.code(), e.getMessage());
        }
        planAudit("plan audit: approve plan=" + planId + " by=" + actor);
        return Result.ok(executePlan(plan, "plan-approve:" + actor));
    }

    /** Command path: deny a stored pending plan (requester or op only). */
    public Result denyPlan(String planId, String actor, boolean op) {
        long now = clock.getAsLong();
        PlanRegistry.Plan plan;
        try {
            plan = plans.requirePending(planId, actor, op, now);
        } catch (PlanRegistry.PlanException e) {
            return Result.err(e.code(), e.getMessage());
        }
        plans.deny(plan, now);
        planAudit("plan audit: deny plan=" + planId + " by=" + actor);
        ObjectNode out = MAPPER.createObjectNode();
        out.put("plan_id", plan.id());
        out.put("status", PlanRegistry.Status.DENIED.id());
        return Result.ok(out);
    }

    /** True when the player still has a pending plan (command gates use this per call). */
    public boolean hasPendingRequester(String playerName) {
        return plans.hasPendingRequester(playerName, clock.getAsLong());
    }

    /**
     * plan_layout: compute a deterministic hotel plan server-side (dry run by
     * default). apply=true pre-checks the session extent and journals the
     * returned ops through the same path as apply_ops.
     */
    private Result planLayout(JsonNode a) {
        ObjectNode plan = PlanLayout.build(a);
        if (!plan.path("ok").asBoolean()) return Result.ok(plan);
        if (!a.path("apply").asBoolean(false)) return Result.ok(plan);
        SessionRegistry.Session s = session(a);
        if (s == null) return Result.err("session_inactive", "session is not active");
        sessions.expireStale(clock.getAsLong());
        JsonNode origin = a.path("origin");
        JsonNode fp = a.path("footprint");
        int height = a.path("floors").asInt(0) * a.path("floor_height").asInt(0)
            + (a.path("roof").asBoolean(false) ? 1 : 0);
        Bounds bb = new Bounds(origin.get(0).asInt(), origin.get(1).asInt(), origin.get(2).asInt(),
            fp.path("dx").asInt(), height, fp.path("dz").asInt());
        if (!sessions.contains(s, bb)) return Result.err("out_of_extent", "layout outside session extent");
        ObjectNode batch = MAPPER.createObjectNode();
        batch.put("session_id", s.id());
        ObjectNode applied = MAPPER.createObjectNode();
        JsonNode opsNode = plan.get("ops");
        JsonNode batchesNode = plan.get("ops_batches");
        if (opsNode != null && opsNode.isArray()) {
            batch.set("ops", opsNode);
            Result r = applyOps(batch);
            if (!r.ok()) return r;
            applied = (ObjectNode) r.body();
        } else if (batchesNode != null && batchesNode.isArray()) {
            long seq = 0;
            long seqEnd = 0;
            long executed = 0;
            long totalOps = 0;
            for (JsonNode b : batchesNode) totalOps += b.size();
            String ticket = null;
            int n = 0;
            Long errorIndex = null;
            String error = null;
            String errorCode = null;
            for (JsonNode b : batchesNode) {
                batch.set("ops", b);
                Result r = applyOps(batch);
                if (!r.ok()) return r;
                JsonNode body = r.body();
                if (ticket == null && body.has("ticket_id")) ticket = body.path("ticket_id").asText();
                if (seq == 0 && body.has("seq")) seq = body.path("seq").asLong();
                if (body.has("seq_end")) seqEnd = body.path("seq_end").asLong();
                long batchExecuted = body.path("executed").asLong();
                long offset = executed;
                executed += batchExecuted;
                n++;
                if (body.has("error_index")) {
                    errorIndex = offset + body.path("error_index").asLong();
                    error = body.path("error").asText();
                    errorCode = body.path("code").asText("");
                    break;
                }
            }
            applied.put("ticket_id", ticket == null ? "" : ticket);
            applied.put("executed", executed);
            applied.put("remaining", totalOps - executed);
            applied.put("seq", seq);
            applied.put("seq_end", seqEnd);
            applied.put("batches", n);
            if (errorIndex != null) {
                applied.put("error_index", errorIndex);
                applied.put("error", error);
                if (!errorCode.isEmpty()) applied.put("code", errorCode);
            }
        } else {
            return Result.err("internal", "plan produced no ops");
        }
        ObjectNode out = plan.deepCopy();
        out.set("applied", applied);
        return Result.ok(out);
    }

    /**
     * move_region = copy_region + paste_clipboard + move_clear enqueued in order
     * (3 journal entries, guarded clear). Layer-1 failures return the apply_ops
     * partial shape {executed, error_index, error, code, remaining}.
     */
    private Result moveRegion(SessionRegistry.Session s, JsonNode a, boolean kick) {
        if (!a.path("delete_source").asBoolean(false)) {
            return movePartial(0, "move_region requires delete_source:true in v1 (cut semantics)", "schema");
        }
        Bounds srcBox = boundsOfObject(a.path("src"));
        if (srcBox == null) return movePartial(0, "src must be {min:[x,y,z],max:[x,y,z]}", "schema");
        if (!sessions.contains(s, srcBox)) return movePartial(0, "src outside session extent", "out_of_extent");
        if (srcBox.volume() > bulkOpsPerCall) return movePartial(0, "src too large; split the call", "op_too_large");
        JsonNode dst = a.path("dst");
        if (!dst.isArray() || dst.size() != 3) return movePartial(1, "dst must be [x,y,z]", "schema");
        Bounds dstBox = new Bounds(dst.get(0).asInt(), dst.get(1).asInt(), dst.get(2).asInt(),
            srcBox.dx(), srcBox.dy(), srcBox.dz());
        if (!sessions.contains(s, dstBox)) return movePartial(1, "dst outside session extent", "out_of_extent");
        String moveId = java.util.UUID.randomUUID().toString();
        ObjectNode copy = MAPPER.createObjectNode();
        copy.put("session_id", s.id());
        copy.set("box", a.path("src"));
        copy.put("move_id", moveId);
        ObjectNode paste = MAPPER.createObjectNode();
        paste.put("session_id", s.id());
        paste.set("anchor", dst);
        paste.put("rotation", 0);
        paste.put("mirror", "none");
        paste.put("move_id", moveId);
        paste.set("extent", extentNode(s));
        ObjectNode clear = MAPPER.createObjectNode();
        clear.put("session_id", s.id());
        clear.set("region", a.path("src"));
        clear.put("move_id", moveId);
        long first = journal.enqueue(s.id(), "copy_region", copy).seq();
        journal.enqueue(s.id(), "paste_clipboard", paste);
        long last = journal.enqueue(s.id(), "move_clear", clear).seq();
        if (kick) drainer.kick(s.id());
        ObjectNode out = MAPPER.createObjectNode();
        out.put("ticket_id", s.id() + ":" + first);
        out.put("seq", first);
        out.put("seq_end", last);
        out.put("ops", 3);
        out.put("move_id", moveId);
        out.put("executed", 3);
        out.put("remaining", 0);
        return Result.ok(out);
    }

    /** Session extent as {min:[x,y,z],max:[x,y,z]} for apply-time destination checks. */
    private static ObjectNode extentNode(SessionRegistry.Session s) {
        ObjectNode out = MAPPER.createObjectNode();
        ArrayNode min = out.putArray("min");
        min.add(s.x()).add(s.y()).add(s.z());
        ArrayNode max = out.putArray("max");
        max.add(s.x() + s.dx() - 1).add(s.y() + s.dy() - 1).add(s.z() + s.dz() - 1);
        return out;
    }

    private static Result movePartial(int executed, String error, String code) {
        ObjectNode out = MAPPER.createObjectNode();
        out.put("executed", executed);
        out.put("error_index", executed);
        out.put("error", error);
        out.put("code", code);
        out.put("remaining", 3 - executed);
        return Result.ok(out);
    }

    /** Inner apply_ops entry to mutate()-style args: copy fields, drop "op", inject session_id. */
    private static ObjectNode opArgs(String sessionId, JsonNode op) {
        ObjectNode args = MAPPER.createObjectNode();
        args.put("session_id", sessionId);
        op.fields().forEachRemaining(e -> {
            if (!"op".equals(e.getKey())) args.set(e.getKey(), e.getValue());
        });
        return args;
    }

    private static Bounds dstBounds(JsonNode a, Bounds src) {
        JsonNode dst = a.path("dst");
        if (!dst.isArray() || dst.size() != 3) return null;
        return new Bounds(dst.get(0).asInt(), dst.get(1).asInt(), dst.get(2).asInt(),
            src.dx(), src.dy(), src.dz());
    }

    /** Splits a box into sub-boxes of at most CHUNK_BLOCKS; order x,y,z with z fastest. */
    static List<int[]> splitBox(Bounds b) {
        List<int[]> out = new ArrayList<>();
        long slice = (long) b.dy() * b.dz();
        int takeX = slice > CHUNK_BLOCKS ? 1 : (int) Math.max(1, CHUNK_BLOCKS / Math.max(1, slice));
        for (int x0 = b.x(); x0 <= b.maxX(); x0 += takeX) {
            int x1 = Math.min(b.maxX(), x0 + takeX - 1);
            int spanX = x1 - x0 + 1;
            long perX = (long) spanX * b.dy() * b.dz();
            if (perX <= CHUNK_BLOCKS) {
                out.add(new int[]{x0, b.y(), b.z(), x1, b.maxY(), b.maxZ()});
                continue;
            }
            if (b.dz() <= CHUNK_BLOCKS) {
                int takeY = (int) Math.max(1, CHUNK_BLOCKS / ((long) spanX * b.dz()));
                for (int y0 = b.y(); y0 <= b.maxY(); y0 += takeY) {
                    int y1 = Math.min(b.maxY(), y0 + takeY - 1);
                    out.add(new int[]{x0, y0, b.z(), x1, y1, b.maxZ()});
                }
            } else {
                for (int y0 = b.y(); y0 <= b.maxY(); y0++) {
                    for (int z0 = b.z(); z0 <= b.maxZ(); z0 += CHUNK_BLOCKS) {
                        int z1 = Math.min(b.maxZ(), z0 + CHUNK_BLOCKS - 1);
                        out.add(new int[]{x0, y0, z0, x1, y0, z1});
                    }
                }
            }
        }
        return out;
    }

    /** Builds per-chunk payloads; clone_region dst anchors shift, fill_box holes clip per chunk. */
    private static List<JsonNode> chunkPayloads(String tool, JsonNode a, Bounds b) {
        JsonNode dstNode = a.path("dst");
        String boxKey = tool.equals("clone_region") ? "src" : "box";
        List<JsonNode> out = new ArrayList<>();
        for (int[] c : splitBox(b)) {
            ObjectNode p = a.deepCopy();
            ObjectNode target = p.putObject(boxKey);
            ArrayNode min = target.putArray("min");
            min.add(c[0]).add(c[1]).add(c[2]);
            ArrayNode max = target.putArray("max");
            max.add(c[3]).add(c[4]).add(c[5]);
            if (tool.equals("clone_region")) {
                ArrayNode dst = p.putArray("dst");
                dst.add(dstNode.get(0).asInt() + (c[0] - b.x()));
                dst.add(dstNode.get(1).asInt() + (c[1] - b.y()));
                dst.add(dstNode.get(2).asInt() + (c[2] - b.z()));
            }
            if (p.has("holes") && p.get("holes").isArray()) {
                ArrayNode clipped = MAPPER.createArrayNode();
                for (JsonNode h : p.get("holes")) {
                    int hx0 = Math.max(h.path("min").get(0).asInt(), c[0]);
                    int hy0 = Math.max(h.path("min").get(1).asInt(), c[1]);
                    int hz0 = Math.max(h.path("min").get(2).asInt(), c[2]);
                    int hx1 = Math.min(h.path("max").get(0).asInt(), c[3]);
                    int hy1 = Math.min(h.path("max").get(1).asInt(), c[4]);
                    int hz1 = Math.min(h.path("max").get(2).asInt(), c[5]);
                    if (hx0 > hx1 || hy0 > hy1 || hz0 > hz1) continue;
                    ObjectNode n = clipped.addObject();
                    n.putArray("min").add(hx0).add(hy0).add(hz0);
                    n.putArray("max").add(hx1).add(hy1).add(hz1);
                }
                if (clipped.isEmpty()) p.remove("holes");
                else p.set("holes", clipped);
            }
            out.add(p);
        }
        return out;
    }

    public void drain(String sessionId) {
        SessionRegistry.Session s;
        try {
            s = sessions.get(sessionId);
        } catch (RuntimeException e) {
            journal.cancelAll(sessionId);
            return;
        }
        for (OpJournal.JOp op : journal.queued(sessionId)) {
            applier.apply(sessionId, op, s);
        }
    }

    /**
     * Compiles a sugar op to its fill_box(+holes) payload(s) (layer-1 parity
     * with the TS sugar compiler). A wall with more openings than fill_box
     * holes allow (16) expands to several contiguous fill_box segments.
     * Returns null on success, else a schema message.
     */
    private static String compileSugar(String tool, JsonNode a, String sessionId, List<ObjectNode> out) {
        String err = tool.equals("wall_run") ? compileWallRun(a, sessionId, out)
            : compileFloorSlab(a, sessionId, out);
        if (err != null) return err;
        for (ObjectNode payload : out) {
            if (payload.path("block").asText("").isEmpty()) return "material is required";
        }
        return null;
    }

    /** One wall opening: its span on the wall axis plus the emitted hole box. */
    private record WallHole(int hlo, int hhi, ObjectNode node) {}

    /**
     * wall_run semantics: from/to are inclusive base endpoints (same y, one
     * axis); thickness is one block on the perpendicular coordinate. Door
     * openings start at the base row; window openings start one row above it.
     * Opening offsets count from `from` toward `to`. Walls with more than 16
     * openings split into contiguous fill_box segments along the wall axis
     * (fill_box accepts at most 16 holes); no hole is ever cut by a boundary,
     * so the union of segments reproduces the wall exactly.
     */
    private static String compileWallRun(JsonNode a, String sessionId, List<ObjectNode> out) {
        JsonNode from = a.path("from");
        JsonNode to = a.path("to");
        if (!from.isArray() || from.size() != 3) return "wall_run from must be [x,y,z]";
        if (!to.isArray() || to.size() != 3) return "wall_run requires to [x,y,z]";
        String axis = a.path("axis").asText("");
        if (!axis.equals("x") && !axis.equals("z")) return "wall_run axis must be x or z";
        int height = a.path("height").asInt(0);
        if (height < 1 || height > 64) return "wall_run height must be 1..64";
        int fy = from.get(1).asInt();
        if (fy != to.get(1).asInt()) return "wall_run from/to must share the same base y";
        int ai = axis.equals("x") ? 0 : 2;
        int pi = axis.equals("x") ? 2 : 0;
        if (from.get(pi).asInt() != to.get(pi).asInt()) {
            return "wall_run to must run along the " + axis + " axis";
        }
        int aRaw = from.get(ai).asInt();
        int bRaw = to.get(ai).asInt();
        int lo = Math.min(aRaw, bRaw);
        int hi = Math.max(aRaw, bRaw);
        int length = hi - lo + 1;
        int perp = from.get(pi).asInt();
        String block = a.path("material").asText("");

        JsonNode openings = a.path("openings");
        List<WallHole> holes = new ArrayList<>();
        if (openings.isArray() && !openings.isEmpty()) {
            if (openings.size() > 32) return "wall_run openings must be <= 32";
            int dir = bRaw >= aRaw ? 1 : -1;
            for (JsonNode o : openings) {
                int offset = o.path("offset").asInt(-1);
                int width = o.path("width").asInt(0);
                int oh = o.path("height").asInt(0);
                String type = o.path("type").asText("");
                if (!type.equals("door") && !type.equals("window")) return "opening type must be window or door";
                if (offset < 0 || width < 1 || offset + width > length) return "opening outside wall run";
                if (type.equals("door") && oh > height) return "door is taller than the wall";
                if (type.equals("window") && oh + 1 > height) return "window is taller than the wall";
                int s0 = aRaw + dir * offset;
                int s1 = s0 + dir * (width - 1);
                int hlo = Math.min(s0, s1);
                int hhi = Math.max(s0, s1);
                int y0 = fy + (type.equals("door") ? 0 : 1);
                int y1 = y0 + oh - 1;
                ObjectNode hole = MAPPER.createObjectNode();
                ArrayNode hmin = hole.putArray("min");
                ArrayNode hmax = hole.putArray("max");
                if (axis.equals("x")) {
                    hmin.add(hlo).add(y0).add(perp);
                    hmax.add(hhi).add(y1).add(perp);
                } else {
                    hmin.add(perp).add(y0).add(hlo);
                    hmax.add(perp).add(y1).add(hhi);
                }
                holes.add(new WallHole(hlo, hhi, hole));
            }
        }

        if (holes.size() <= 16) {
            List<ObjectNode> nodes = new ArrayList<>();
            for (WallHole h : holes) nodes.add(h.node());
            out.add(wallPayload(sessionId, block, axis, lo, hi, perp, fy, height, nodes));
            return null;
        }

        // >16 openings: stable-sort by wall span and pack contiguous segments.
        holes.sort(java.util.Comparator.comparingInt(WallHole::hlo).thenComparingInt(WallHole::hhi));
        int i = 0;
        int segStart = lo;
        while (i < holes.size()) {
            int end = Math.min(i + 16, holes.size());
            int boundary = hi;
            if (end < holes.size()) {
                int maxHhi = Integer.MIN_VALUE;
                for (int k = i; k < end; k++) maxHhi = Math.max(maxHhi, holes.get(k).hhi());
                if (holes.get(end).hlo() <= maxHhi) {
                    return "wall_run openings overlap too densely to split into <=16-hole fill_box segments";
                }
                boundary = maxHhi;
            }
            List<ObjectNode> nodes = new ArrayList<>();
            for (int k = i; k < end; k++) nodes.add(holes.get(k).node());
            out.add(wallPayload(sessionId, block, axis, segStart, boundary, perp, fy, height, nodes));
            segStart = boundary + 1;
            i = end;
        }
        return null;
    }

    /** fill_box payload for one wall segment: full height, one block thick. */
    private static ObjectNode wallPayload(String sessionId, String block, String axis, int lo, int hi,
                                          int perp, int fy, int height, List<ObjectNode> holes) {
        ObjectNode out = MAPPER.createObjectNode();
        out.put("session_id", sessionId);
        out.put("block", block);
        ObjectNode box = out.putObject("box");
        ArrayNode min = box.putArray("min");
        ArrayNode max = box.putArray("max");
        if (axis.equals("x")) {
            min.add(lo).add(fy).add(perp);
            max.add(hi).add(fy + height - 1).add(perp);
        } else {
            min.add(perp).add(fy).add(lo);
            max.add(perp).add(fy + height - 1).add(hi);
        }
        if (!holes.isEmpty()) {
            ArrayNode arr = out.putArray("holes");
            for (ObjectNode h : holes) arr.add(h);
        }
        return out;
    }

    /** floor_slab semantics: top layer at box.min.y, thickness extends downward. */
    private static String compileFloorSlab(JsonNode a, String sessionId, List<ObjectNode> out) {
        JsonNode b = a.path("box");
        JsonNode mn = b.path("min");
        JsonNode mx = b.path("max");
        if (!mn.isArray() || mn.size() != 3 || !mx.isArray() || mx.size() != 3) {
            return "floor_slab box must be {min:[x,y,z],max:[x,y,z]}";
        }
        for (int i = 0; i < 3; i++) {
            if (mn.get(i).asInt() > mx.get(i).asInt()) return "floor_slab box is inverted";
        }
        int thickness = a.path("thickness").asInt(1);
        if (thickness < 1 || thickness > 16) return "floor_slab thickness must be 1..16";
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("session_id", sessionId);
        payload.put("block", a.path("material").asText(""));
        ObjectNode box = payload.putObject("box");
        ArrayNode min = box.putArray("min");
        ArrayNode max = box.putArray("max");
        min.add(mn.get(0).asInt()).add(mn.get(1).asInt() - thickness + 1).add(mn.get(2).asInt());
        max.add(mx.get(0).asInt()).add(mn.get(1).asInt()).add(mx.get(2).asInt());
        out.add(payload);
        return null;
    }

    /** Layer-1 hole guard: 1..16 boxes, each valid and fully inside the fill box. */
    private static String validateHoles(JsonNode a, Bounds box) {
        JsonNode holes = a.path("holes");
        if (holes.isMissingNode() || holes.isNull()) return null;
        if (!holes.isArray() || holes.size() < 1 || holes.size() > 16) return "holes must be an array of 1..16 boxes";
        for (int i = 0; i < holes.size(); i++) {
            JsonNode h = holes.get(i);
            JsonNode mn = h.path("min");
            JsonNode mx = h.path("max");
            if (!mn.isArray() || mn.size() != 3 || !mx.isArray() || mx.size() != 3) {
                return "holes[" + i + "] must be {min:[x,y,z],max:[x,y,z]}";
            }
            for (int d = 0; d < 3; d++) {
                if (mn.get(d).asInt() > mx.get(d).asInt()) return "holes[" + i + "] is inverted";
            }
            if (box != null) {
                Bounds hb = Bounds.ofCorners(mn.get(0).asInt(), mn.get(1).asInt(), mn.get(2).asInt(),
                    mx.get(0).asInt(), mx.get(1).asInt(), mx.get(2).asInt());
                if (!box.contains(hb)) return "holes[" + i + "] outside box";
            }
        }
        return null;
    }

    private Bounds boundsOf(JsonNode a) {
        JsonNode box = a.has("box") ? a.get("box") : a.has("region") ? a.get("region") : a.get("src");
        if (box == null || !box.isObject()) return null;
        JsonNode min = box.path("min");
        JsonNode max = box.path("max");
        if (!min.isArray() || !max.isArray()) return null;
        return Bounds.ofCorners(min.get(0).asInt(), min.get(1).asInt(), min.get(2).asInt(),
            max.get(0).asInt(), max.get(1).asInt(), max.get(2).asInt());
    }

    private SessionRegistry.Session session(JsonNode a) {
        String id = a.path("session_id").asText("");
        if (id.isEmpty()) return null;
        try {
            SessionRegistry.Session s = sessions.get(id);
            return "active".equals(s.state()) ? s : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
