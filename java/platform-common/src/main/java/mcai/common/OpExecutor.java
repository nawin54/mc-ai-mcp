package mcai.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import mcai.core.Bounds;
import mcai.core.DeniedBlocks;
import mcai.core.RegionClipboard;
import mcai.core.RegionTransforms;
import mcai.core.TemplateCodec;
import mcai.core.control.Providers;

/**
 * Applies queued ops to a world. Snapshots are taken before the first write
 * of each op so undo_last can restore the previous blocks (ring buffer).
 * Spawned decoration entities are tracked per session so undo_last and
 * session_end(keep_blocks=false) can despawn them.
 */
public final class OpExecutor {
    public record Outcome(boolean ok, String reason) {
        public static Outcome applied() { return new Outcome(true, null); }
        public static Outcome applied(String warn) { return new Outcome(true, warn); }
        public static Outcome rejected(String reason) { return new Outcome(false, reason); }
    }

    /** Default entity budget per session. */
    public static final int DEFAULT_ENTITY_MAX = 512;
    /** Max recent failures kept per session for get_status (small and args-free). */
    public static final int RECENT_ERROR_MAX = 3;
    private static final int RECENT_ERROR_MESSAGE_MAX = 160;

    private record EntityRec(long seq, String ref, String type) {}

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final WorldOps world;
    private final SnapshotRing snapshots;
    private final TemplateStore templates;
    private final int entityMax;
    private final Map<String, List<EntityRec>> entities = new HashMap<>();
    private final Map<String, Deque<Providers.RecentError>> recentErrors = new HashMap<>();
    private final RegionClipboard clipboard = new RegionClipboard();
    /** move_id values whose paste stage applied; move_clear refuses anything else. */
    private final Set<String> completedMoves = new HashSet<>();
    /** Adapter-side deny-list; enforced again at apply even when layer 1 already rejected. */
    private volatile Set<String> denied = DeniedBlocks.DEFAULT;

    public OpExecutor(WorldOps world, SnapshotRing snapshots, TemplateStore templates) {
        this(world, snapshots, templates, DEFAULT_ENTITY_MAX);
    }

    public OpExecutor(WorldOps world, SnapshotRing snapshots, TemplateStore templates, int entityMax) {
        this.world = world;
        this.snapshots = snapshots;
        this.templates = templates;
        this.entityMax = entityMax;
    }

    /** Live deny-list swap (config reload / /aibuild config deny); null restores the default. */
    public void setDeniedBlocks(Set<String> ids) {
        this.denied = ids == null ? DeniedBlocks.DEFAULT : Set.copyOf(ids);
    }

    /** Live spawned-entity count for one session (0 when unknown). */
    public int entityCount(String sessionId) {
        List<EntityRec> list = entities.get(sessionId);
        return list == null ? 0 : list.size();
    }

    /** Session clipboard shared with the router/tests (memory only). */
    public RegionClipboard clipboard() {
        return clipboard;
    }

    /** @param op dispatch frame op: {seq, type, payload:{...tool args}} */
    public Outcome apply(JsonNode op) {
        return apply(op, null);
    }

    /** @param extent session extent (null skips the destination bounds check; tests pass it explicitly) */
    public Outcome apply(JsonNode op, Bounds extent) {
        long seq = op.path("seq").asLong();
        String type = op.path("type").asText();
        JsonNode p = op.path("payload");
        long ts = System.currentTimeMillis();
        long t0 = System.nanoTime();
        Outcome outcome;
        try {
            outcome = applyInner(seq, type, p, extent);
        } catch (RegionTransforms.UnsupportedState e) {
            outcome = Outcome.rejected(e.getMessage());
        } catch (RuntimeException e) {
            outcome = Outcome.rejected(e.getClass().getSimpleName());
        }
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        TimingLog.opApply(ts, seq, type, outcome.ok(), outcome.reason(), ms, blocksOf(type, p));
        if (!outcome.ok()) recordError(p.path("session_id").asText(""), seq, type, outcome.reason());
        return outcome;
    }

    /** Newest-last failed ops for one session; empty when none or unknown. */
    public synchronized List<Providers.RecentError> recentErrors(String sessionId) {
        Deque<Providers.RecentError> ring = recentErrors.get(sessionId);
        return ring == null ? List.of() : List.copyOf(ring);
    }

    private synchronized void recordError(String sessionId, long seq, String op, String reason) {
        if (sessionId == null || sessionId.isEmpty() || reason == null) return;
        int colon = reason.indexOf(':');
        String code = colon > 0 ? reason.substring(0, colon) : reason;
        String message = reason.length() > RECENT_ERROR_MESSAGE_MAX
            ? reason.substring(0, RECENT_ERROR_MESSAGE_MAX) : reason;
        Deque<Providers.RecentError> ring = recentErrors.computeIfAbsent(sessionId, k -> new ArrayDeque<>());
        ring.addLast(new Providers.RecentError(seq, op, code, message));
        while (ring.size() > RECENT_ERROR_MAX) ring.removeFirst();
    }

    private Outcome applyInner(long seq, String type, JsonNode p, Bounds extent) {
        return switch (type) {
            case "fill_box" -> fillBox(seq, p);
            case "replace_blocks" -> replaceBlocks(seq, p);
            case "set_block" -> setBlock(seq, p);
            case "clone_region" -> cloneRegion(seq, p);
            case "copy_region" -> copyRegion(p);
            case "paste_clipboard" -> pasteClipboard(seq, p, extent);
            case "move_clear" -> moveClear(seq, p);
            case "save_template" -> saveTemplate(p);
            case "paste_template" -> pasteTemplate(seq, p);
            case "clear_foundation" -> clearFoundation(seq, p);
            case "undo_last" -> undoLast(p);
            case "spawn_armor_stand", "spawn_display", "spawn_item_frame", "summon_mob" -> spawnEntity(seq, type, p);
            case "session_end" -> sessionEnd(p);
            default -> Outcome.rejected("unsupported_op");
        };
    }

    /** Volume touched by bulk ops for throughput reporting; -1 when not applicable. */
    private static long blocksOf(String type, JsonNode p) {
        return switch (type) {
            case "fill_box", "replace_blocks" -> volume(p.path("box"));
            case "clone_region" -> volume(p.path("src"));
            case "copy_region" -> volume(p.path("box"));
            case "paste_clipboard" -> volume(p.path("box"));
            case "move_clear" -> volume(p.path("region"));
            case "clear_foundation" -> volume(p.path("region"));
            default -> -1;
        };
    }

    private static long volume(JsonNode box) {
        JsonNode min = box.path("min");
        JsonNode max = box.path("max");
        if (!min.isArray() || !max.isArray() || min.size() != 3 || max.size() != 3) return -1;
        long dx = (long) max.get(0).asLong() - min.get(0).asLong() + 1;
        long dy = (long) max.get(1).asLong() - min.get(1).asLong() + 1;
        long dz = (long) max.get(2).asLong() - min.get(2).asLong() + 1;
        if (dx <= 0 || dy <= 0 || dz <= 0) return -1;
        return dx * dy * dz;
    }

    private Outcome fillBox(long seq, JsonNode p) {
        String deniedId = deniedId(p.path("block").asText(""));
        if (deniedId != null) return Outcome.rejected("denied_block:" + deniedId);
        JsonNode min = p.path("box").path("min");
        JsonNode max = p.path("box").path("max");
        int minX = min.get(0).asInt();
        int minY = min.get(1).asInt();
        int minZ = min.get(2).asInt();
        int maxX = max.get(0).asInt();
        int maxY = max.get(1).asInt();
        int maxZ = max.get(2).asInt();
        int dx = maxX - minX + 1;
        int dy = maxY - minY + 1;
        int dz = maxZ - minZ + 1;
        Map<String, String> states = statesOf(p.path("states"));
        if (states != null && !world.supportsBlockStates()) return Outcome.rejected("block_states_unsupported");
        List<int[]> holes = holesOf(p);
        byte[] before = world.snapshot(minX, minY, minZ, dx, dy, dz);
        WorldOps.BlockWrite write;
        if (holes == null) {
            write = states == null
                ? WorldOps.BlockWrite.of(world.fillBox(minX, minY, minZ, maxX, maxY, maxZ, p.path("block").asText()) > 0)
                : world.fillBoxWithStates(minX, minY, minZ, maxX, maxY, maxZ, p.path("block").asText(), states);
        } else {
            // Mask fill: same per-block membership test as replace_blocks, skipping hole boxes.
            String block = p.path("block").asText();
            int filled = 0;
            int ignored = 0;
            for (int x = minX; x <= maxX; x++) {
                for (int y = minY; y <= maxY; y++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        if (inHoles(x, y, z, holes)) continue;
                        WorldOps.BlockWrite w = states == null
                            ? WorldOps.BlockWrite.of(world.setBlock(x, y, z, block))
                            : world.setBlockWithStates(x, y, z, block, states);
                        if (w.ok()) filled++;
                        ignored = Math.max(ignored, w.ignoredStates());
                    }
                }
            }
            if (filled == 0) return Outcome.rejected("empty_fill");
            write = new WorldOps.BlockWrite(true, ignored);
        }
        if (!write.ok()) return Outcome.rejected("write_failed");
        snapshots.push(new SnapshotRing.Snap(seq, "fill_box", minX, minY, minZ, before));
        return warn(write);
    }

    /** Hole boxes as {minX,minY,minZ,maxX,maxY,maxZ}; null when the payload has no holes. */
    private static List<int[]> holesOf(JsonNode p) {
        JsonNode node = p.path("holes");
        if (node.isMissingNode() || node.isNull() || !node.isArray()) return null;
        List<int[]> out = new ArrayList<>();
        for (JsonNode h : node) {
            JsonNode mn = h.path("min");
            JsonNode mx = h.path("max");
            if (!mn.isArray() || mn.size() != 3 || !mx.isArray() || mx.size() != 3) continue;
            out.add(new int[]{mn.get(0).asInt(), mn.get(1).asInt(), mn.get(2).asInt(),
                mx.get(0).asInt(), mx.get(1).asInt(), mx.get(2).asInt()});
        }
        return out.isEmpty() ? null : out;
    }

    private static boolean inHoles(int x, int y, int z, List<int[]> holes) {
        for (int[] h : holes) {
            if (x >= h[0] && x <= h[3] && y >= h[1] && y <= h[4] && z >= h[2] && z <= h[5]) return true;
        }
        return false;
    }

    /** Mask replacement: only blocks whose type id is in {@code from} become {@code to}. */
    private Outcome replaceBlocks(long seq, JsonNode p) {
        String deniedId = deniedId(p.path("to").asText(""));
        if (deniedId != null) return Outcome.rejected("denied_block:" + deniedId);
        JsonNode min = p.path("box").path("min");
        JsonNode max = p.path("box").path("max");
        int minX = min.get(0).asInt();
        int minY = min.get(1).asInt();
        int minZ = min.get(2).asInt();
        int maxX = max.get(0).asInt();
        int maxY = max.get(1).asInt();
        int maxZ = max.get(2).asInt();
        Set<String> from = new HashSet<>();
        JsonNode fromNode = p.path("from");
        if (fromNode.isArray()) {
            for (JsonNode n : fromNode) from.add(n.asText());
        } else if (fromNode.isTextual()) {
            from.add(fromNode.asText());
        }
        String to = p.path("to").asText();
        Map<String, String> toStates = statesOf(p.path("to_states"));
        if (toStates != null && !world.supportsBlockStates()) return Outcome.rejected("block_states_unsupported");
        byte[] before = world.snapshot(minX, minY, minZ, maxX - minX + 1, maxY - minY + 1, maxZ - minZ + 1);
        int matched = 0;
        int changed = 0;
        int ignored = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if (!from.contains(world.blockAt(x, y, z))) continue;
                    matched++;
                    WorldOps.BlockWrite w = toStates == null
                        ? WorldOps.BlockWrite.of(world.setBlock(x, y, z, to))
                        : world.setBlockWithStates(x, y, z, to, toStates);
                    if (w.ok()) changed++;
                    ignored = Math.max(ignored, w.ignoredStates());
                }
            }
        }
        if (matched == 0) return Outcome.applied();
        if (changed == 0) return Outcome.rejected("write_failed");
        snapshots.push(new SnapshotRing.Snap(seq, "replace_blocks", minX, minY, minZ, before));
        return ignored > 0 ? Outcome.applied("states_ignored:" + ignored) : Outcome.applied();
    }

    private Outcome setBlock(long seq, JsonNode p) {
        String deniedId = deniedId(p.path("block").asText(""));
        if (deniedId != null) return Outcome.rejected("denied_block:" + deniedId);
        JsonNode pos = p.path("pos");
        int x = pos.get(0).asInt();
        int y = pos.get(1).asInt();
        int z = pos.get(2).asInt();
        Map<String, String> states = statesOf(p.path("states"));
        if (states != null && !world.supportsBlockStates()) return Outcome.rejected("block_states_unsupported");
        byte[] before = world.snapshot(x, y, z, 1, 1, 1);
        WorldOps.BlockWrite write = states == null
            ? WorldOps.BlockWrite.of(world.setBlock(x, y, z, p.path("block").asText()))
            : world.setBlockWithStates(x, y, z, p.path("block").asText(), states);
        if (!write.ok()) return Outcome.rejected("write_failed");
        snapshots.push(new SnapshotRing.Snap(seq, "set_block", x, y, z, before));
        return warn(write);
    }

    private Outcome cloneRegion(long seq, JsonNode p) {
        JsonNode src = p.path("src").path("min");
        JsonNode srcMax = p.path("src").path("max");
        JsonNode dst = p.path("dst");
        int minX = src.get(0).asInt();
        int minY = src.get(1).asInt();
        int minZ = src.get(2).asInt();
        int maxX = srcMax.get(0).asInt();
        int maxY = srcMax.get(1).asInt();
        int maxZ = srcMax.get(2).asInt();
        int dx = maxX - minX + 1;
        int dy = maxY - minY + 1;
        int dz = maxZ - minZ + 1;
        String[][][] blocks = new String[dx][dy][dz];
        for (int x = 0; x < dx; x++) {
            for (int y = 0; y < dy; y++) {
                for (int z = 0; z < dz; z++) {
                    blocks[x][y][z] = world.blockAt(minX + x, minY + y, minZ + z);
                }
            }
        }
        int toX = dst.get(0).asInt();
        int toY = dst.get(1).asInt();
        int toZ = dst.get(2).asInt();
        snapshots.push(new SnapshotRing.Snap(seq, "clone_region", toX, toY, toZ, world.snapshot(toX, toY, toZ, dx, dy, dz)));
        for (int x = 0; x < dx; x++) {
            for (int y = 0; y < dy; y++) {
                for (int z = 0; z < dz; z++) {
                    world.setBlock(toX + x, toY + y, toZ + z, blocks[x][y][z]);
                }
            }
        }
        return Outcome.applied();
    }

    /** Snapshot a box into the per-session clipboard (block id + states + relative pos). */
    private Outcome copyRegion(JsonNode p) {
        String sid = p.path("session_id").asText("");
        if (sid.isEmpty()) return Outcome.rejected("session_inactive");
        JsonNode min = p.path("box").path("min");
        JsonNode max = p.path("box").path("max");
        int minX = min.get(0).asInt();
        int minY = min.get(1).asInt();
        int minZ = min.get(2).asInt();
        int dx = max.get(0).asInt() - minX + 1;
        int dy = max.get(1).asInt() - minY + 1;
        int dz = max.get(2).asInt() - minZ + 1;
        long vol = (long) dx * dy * dz;
        if (dx <= 0 || dy <= 0 || dz <= 0) return Outcome.rejected("schema");
        if (vol > RegionClipboard.MAX_VOLUME) return Outcome.rejected("op_too_large");
        String probe = world.blockStateAt(minX, minY, minZ);
        boolean statesRead = probe != null;
        List<RegionClipboard.Entry> entries = new ArrayList<>((int) vol);
        for (int x = 0; x < dx; x++) {
            for (int y = 0; y < dy; y++) {
                for (int z = 0; z < dz; z++) {
                    String full = statesRead ? world.blockStateAt(minX + x, minY + y, minZ + z) : null;
                    String id = full;
                    Map<String, String> states = null;
                    if (full != null) {
                        int br = full.indexOf('[');
                        if (br >= 0 && full.endsWith("]")) {
                            id = full.substring(0, br);
                            states = parseStates(full.substring(br + 1, full.length() - 1));
                        }
                    } else {
                        id = world.blockAt(minX + x, minY + y, minZ + z);
                    }
                    entries.add(new RegionClipboard.Entry(x, y, z, id, states));
                }
            }
        }
        clipboard.put(new RegionClipboard.Snapshot(sid, p.path("move_id").asText(""), dx, dy, dz, statesRead, entries));
        return Outcome.applied();
    }

    private static Map<String, String> parseStates(String body) {
        Map<String, String> out = new HashMap<>();
        for (String pair : body.split(",")) {
            int eq = pair.indexOf('=');
            if (eq > 0) out.put(pair.substring(0, eq), pair.substring(eq + 1));
        }
        return out.isEmpty() ? null : out;
    }

    /** Place the clipboard with rotation/mirror; one undo snapshot covers the whole paste. */
    private Outcome pasteClipboard(long seq, JsonNode p, Bounds extent) {
        String sid = p.path("session_id").asText("");
        RegionClipboard.Snapshot snap = clipboard.get(sid);
        if (snap == null || snap.entries().isEmpty()) return Outcome.rejected("clipboard_empty");
        String moveId = p.path("move_id").asText("");
        if (!moveId.isEmpty() && !moveId.equals(snap.moveId())) return Outcome.rejected("clipboard_changed");
        int rotation = p.path("rotation").asInt(0);
        if (rotation != 0 && rotation != 90 && rotation != 180 && rotation != 270) {
            return Outcome.rejected("schema");
        }
        String mirrorText = p.path("mirror").asText("none");
        int mirror = mirrorText.equals("x") ? 1 : mirrorText.equals("z") ? 2 : 0;
        if (!mirrorText.equals("none") && mirror == 0) return Outcome.rejected("schema");
        JsonNode anchor = p.path("anchor");
        if (!anchor.isArray() || anchor.size() != 3) return Outcome.rejected("schema");
        int ax = anchor.get(0).asInt();
        int ay = anchor.get(1).asInt();
        int az = anchor.get(2).asInt();
        int[] dims = RegionTransforms.rotatedDims(snap.dx(), snap.dy(), snap.dz(), rotation);
        Bounds dst = new Bounds(ax, ay, az, dims[0], dims[1], dims[2]);
        Bounds limit = extent != null ? extent : boundsOf(p.path("extent"));
        if (limit != null && !limit.contains(dst)) return Outcome.rejected("out_of_extent");
        if (dst.volume() > RegionClipboard.MAX_VOLUME) return Outcome.rejected("op_too_large");
        int deniedIndex = 0;
        for (RegionClipboard.Entry e : snap.entries()) {
            String deniedId = deniedId(e.block());
            if (deniedId != null) return Outcome.rejected("denied_block:" + deniedId + ":" + deniedIndex);
            deniedIndex++;
        }
        List<RegionTransforms.Cell> cells;
        try {
            cells = RegionTransforms.transform(snap.entries(), snap.dx(), snap.dy(), snap.dz(), rotation, mirror);
        } catch (RegionTransforms.UnsupportedState e) {
            return Outcome.rejected(e.getMessage());
        }
        boolean airOnly = p.path("replace_air_only").asBoolean(false);
        byte[] before = world.snapshot(ax, ay, az, dims[0], dims[1], dims[2]);
        int written = 0;
        int ignored = 0;
        for (RegionTransforms.Cell c : cells) {
            int x = ax + c.x();
            int y = ay + c.y();
            int z = az + c.z();
            if (airOnly && !"minecraft:air".equals(world.blockAt(x, y, z))) continue;
            WorldOps.BlockWrite w = c.states() == null || c.states().isEmpty()
                ? WorldOps.BlockWrite.of(world.setBlock(x, y, z, c.block()))
                : world.setBlockWithStates(x, y, z, c.block(), c.states());
            if (w.ok()) written++;
            ignored = Math.max(ignored, w.ignoredStates());
        }
        if (written == 0) return Outcome.rejected("empty_paste");
        snapshots.push(new SnapshotRing.Snap(seq, "paste_clipboard", ax, ay, az, before));
        if (!moveId.isEmpty()) {
            synchronized (this) {
                completedMoves.add(sid + "|" + moveId);
            }
        }
        if (ignored > 0) return Outcome.applied("states_ignored:" + ignored);
        if (!snap.statesRead()) return Outcome.applied("states_lost");
        return Outcome.applied();
    }

    /** Clear the move source; refuses unless the tagged paste stage applied first. */
    private Outcome moveClear(long seq, JsonNode p) {
        String sid = p.path("session_id").asText("");
        String moveId = p.path("move_id").asText("");
        synchronized (this) {
            if (moveId.isEmpty() || !completedMoves.remove(sid + "|" + moveId)) {
                return Outcome.rejected("move_aborted");
            }
        }
        JsonNode min = p.path("region").path("min");
        JsonNode max = p.path("region").path("max");
        int minX = min.get(0).asInt();
        int minY = min.get(1).asInt();
        int minZ = min.get(2).asInt();
        int dx = max.get(0).asInt() - minX + 1;
        int dy = max.get(1).asInt() - minY + 1;
        int dz = max.get(2).asInt() - minZ + 1;
        if (dx <= 0 || dy <= 0 || dz <= 0) return Outcome.rejected("schema");
        snapshots.push(new SnapshotRing.Snap(seq, "move_clear", minX, minY, minZ,
            world.snapshot(minX, minY, minZ, dx, dy, dz)));
        world.fillBox(minX, minY, minZ, max.get(0).asInt(), max.get(1).asInt(), max.get(2).asInt(),
            "minecraft:air");
        return Outcome.applied();
    }

    private Outcome saveTemplate(JsonNode p) {
        String name = p.path("name").asText();
        JsonNode min = p.path("region").path("min");
        JsonNode max = p.path("region").path("max");
        int minX = min.get(0).asInt();
        int minY = min.get(1).asInt();
        int minZ = min.get(2).asInt();
        int maxX = max.get(0).asInt();
        int maxY = max.get(1).asInt();
        int maxZ = max.get(2).asInt();
        ObjectNode bounds = MAPPER.createObjectNode();
        bounds.set("min", min);
        bounds.set("max", max);
        ArrayNode ops = MAPPER.createArrayNode();
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    String id = world.blockAt(x, y, z);
                    if ("minecraft:air".equals(id)) continue;
                    ObjectNode op = MAPPER.createObjectNode();
                    op.put("op", "set_block");
                    op.put("x", x - minX);
                    op.put("y", y - minY);
                    op.put("z", z - minZ);
                    op.put("block", id);
                    ops.add(op);
                }
            }
        }
        templates.save(name, bounds, ops);
        return Outcome.applied();
    }

    private Outcome pasteTemplate(long seq, JsonNode p) {
        if (!templates.exists(p.path("template").asText())) return Outcome.rejected("unknown_template");
        TemplateCodec.TemplateDef def = templates.load(p.path("template").asText());
        for (JsonNode op : def.ops()) {
            String deniedId = deniedId(op.path("block").asText(""));
            if (deniedId != null) return Outcome.rejected("denied_block:" + deniedId);
        }
        JsonNode anchor = p.path("anchor");
        int ax = anchor.get(0).asInt();
        int ay = anchor.get(1).asInt();
        int az = anchor.get(2).asInt();
        JsonNode bmin = def.bounds().path("min");
        JsonNode bmax = def.bounds().path("max");
        int dx = bmax.get(0).asInt() - bmin.get(0).asInt() + 1;
        int dy = bmax.get(1).asInt() - bmin.get(1).asInt() + 1;
        int dz = bmax.get(2).asInt() - bmin.get(2).asInt() + 1;
        snapshots.push(new SnapshotRing.Snap(seq, "paste_template", ax, ay, az, world.snapshot(ax, ay, az, dx, dy, dz)));
        for (JsonNode op : def.ops()) {
            world.setBlock(ax + op.path("x").asInt(), ay + op.path("y").asInt(), az + op.path("z").asInt(),
                op.path("block").asText());
        }
        return Outcome.applied();
    }

    private Outcome clearFoundation(long seq, JsonNode p) {
        JsonNode min = p.path("region").path("min");
        JsonNode max = p.path("region").path("max");
        int depth = Math.max(1, Math.min(32, p.path("depth").asInt(2)));
        int minX = min.get(0).asInt();
        int minZ = min.get(2).asInt();
        int maxX = max.get(0).asInt();
        int maxZ = max.get(2).asInt();
        int topY = max.get(1).asInt();
        int bottomY = Math.max(min.get(1).asInt(), topY - depth + 1);
        snapshots.push(new SnapshotRing.Snap(seq, "clear_foundation", minX, bottomY, minZ,
            world.snapshot(minX, bottomY, minZ, maxX - minX + 1, topY - bottomY + 1, maxZ - minZ + 1)));
        world.fillBox(minX, bottomY, minZ, maxX, topY, maxZ, "minecraft:air");
        return Outcome.applied();
    }

    private Outcome undoLast(JsonNode p) {
        int count = Math.max(1, Math.min(64, p.path("ops").asInt(1)));
        int reverted = 0;
        for (int i = 0; i < count; i++) {
            var snap = snapshots.pop();
            if (snap.isEmpty()) break;
            SnapshotRing.Snap s = snap.get();
            if (s.region().startsWith("entity")) {
                String ref = new String(s.data(), StandardCharsets.UTF_8);
                world.removeEntity(ref);
                removeEntityRec(ref);
            } else {
                world.restore(s.data(), s.minX(), s.minY(), s.minZ());
            }
            reverted++;
        }
        return reverted > 0 ? Outcome.applied() : Outcome.rejected("nothing_to_undo");
    }

    private Outcome spawnEntity(long seq, String type, JsonNode p) {
        String sid = p.path("session_id").asText("");
        JsonNode pos = p.path("pos");
        if (!pos.isArray() || pos.size() != 3) return Outcome.rejected("bad_pos");
        int x = pos.get(0).asInt();
        int y = pos.get(1).asInt();
        int z = pos.get(2).asInt();
        List<EntityRec> list = entities.computeIfAbsent(sid, k -> new ArrayList<>());
        if (list.size() >= entityMax) return Outcome.rejected("entity_limit");
        String ref = world.spawnEntity(type, x, y, z, p);
        if (ref == null) {
            String reason = type.equals("spawn_display") ? "display_unsupported" : "entity_decor_unsupported";
            if (type.equals("summon_mob")) {
                String entityType = p.path("type").asText("");
                if (!entityType.isEmpty()) reason += ": " + entityType;
            }
            return Outcome.rejected(reason);
        }
        list.add(new EntityRec(seq, ref, type));
        snapshots.push(new SnapshotRing.Snap(seq, "entity:" + type, x, y, z, ref.getBytes(StandardCharsets.UTF_8)));
        return Outcome.applied();
    }

    private Outcome sessionEnd(JsonNode p) {
        String sid = p.path("session_id").asText("");
        List<EntityRec> list = entities.remove(sid);
        if (list != null && !p.path("keep_blocks").asBoolean(true)) {
            for (EntityRec rec : list) world.removeEntity(rec.ref());
        }
        clipboard.clear(sid);
        synchronized (this) {
            recentErrors.remove(sid);
            completedMoves.removeIf(id -> id.startsWith(sid + "|"));
        }
        return Outcome.applied();
    }

    private void removeEntityRec(String ref) {
        for (Map.Entry<String, List<EntityRec>> e : entities.entrySet()) {
            e.getValue().removeIf(rec -> rec.ref().equals(ref));
        }
    }

    /** {min:[..],max:[..]} bounds node or null. */
    private static Bounds boundsOf(JsonNode box) {
        JsonNode min = box.path("min");
        JsonNode max = box.path("max");
        if (!min.isArray() || min.size() != 3 || !max.isArray() || max.size() != 3) return null;
        return Bounds.ofCorners(min.get(0).asInt(), min.get(1).asInt(), min.get(2).asInt(),
            max.get(0).asInt(), max.get(1).asInt(), max.get(2).asInt());
    }

    private static Outcome warn(WorldOps.BlockWrite write) {
        return write.ignoredStates() > 0 ? Outcome.applied("states_ignored:" + write.ignoredStates()) : Outcome.applied();
    }

    /** Normalized denied id, or null when the block may be placed. */
    private String deniedId(String blockId) {
        return DeniedBlocks.blocked(denied, blockId) ? blockId.toLowerCase(java.util.Locale.ROOT) : null;
    }

    /** Payload states map (stringified) or null when absent/empty. */
    private static Map<String, String> statesOf(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull() || !node.isObject() || node.isEmpty()) return null;
        Map<String, String> out = new HashMap<>();
        node.fields().forEachRemaining(e -> {
            JsonNode v = e.getValue();
            out.put(e.getKey(), v.isTextual() ? v.asText() : v.asText());
        });
        return out;
    }
}
