package mcai.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.HashSet;
import java.util.Set;
import mcai.core.TemplateCodec;

/**
 * Applies queued ops to a world. Snapshots are taken before the first write
 * of each op so undo_last can restore the previous blocks (ring buffer).
 */
public final class OpExecutor {
    public record Outcome(boolean ok, String reason) {
        public static Outcome applied() { return new Outcome(true, null); }
        public static Outcome rejected(String reason) { return new Outcome(false, reason); }
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final WorldOps world;
    private final SnapshotRing snapshots;
    private final TemplateStore templates;

    public OpExecutor(WorldOps world, SnapshotRing snapshots, TemplateStore templates) {
        this.world = world;
        this.snapshots = snapshots;
        this.templates = templates;
    }

    /** @param op dispatch frame op: {seq, type, payload:{...tool args}} */
    public Outcome apply(JsonNode op) {
        long seq = op.path("seq").asLong();
        String type = op.path("type").asText();
        JsonNode p = op.path("payload");
        try {
            return switch (type) {
                case "fill_box" -> fillBox(seq, p);
                case "replace_blocks" -> replaceBlocks(seq, p);
                case "set_block" -> setBlock(seq, p);
                case "clone_region" -> cloneRegion(seq, p);
                case "save_template" -> saveTemplate(p);
                case "paste_template" -> pasteTemplate(seq, p);
                case "clear_foundation" -> clearFoundation(seq, p);
                case "undo_last" -> undoLast(p);
                default -> Outcome.rejected("unsupported_op");
            };
        } catch (RuntimeException e) {
            return Outcome.rejected(e.getClass().getSimpleName());
        }
    }

    private Outcome fillBox(long seq, JsonNode p) {
        JsonNode min = p.path("box").path("min");
        JsonNode max = p.path("box").path("max");
        int minX = min.get(0).asInt();
        int minY = min.get(1).asInt();
        int minZ = min.get(2).asInt();
        int dx = max.get(0).asInt() - minX + 1;
        int dy = max.get(1).asInt() - minY + 1;
        int dz = max.get(2).asInt() - minZ + 1;
        byte[] before = world.snapshot(minX, minY, minZ, dx, dy, dz);
        int placed = world.fillBox(
            minX, minY, minZ,
            max.get(0).asInt(), max.get(1).asInt(), max.get(2).asInt(),
            p.path("block").asText());
        if (placed > 0) {
            snapshots.push(new SnapshotRing.Snap(seq, "fill_box", minX, minY, minZ, before));
        }
        return placed > 0 ? Outcome.applied() : Outcome.rejected("write_failed");
    }

    /** Mask replacement: only blocks whose type id is in {@code from} become {@code to}. */
    private Outcome replaceBlocks(long seq, JsonNode p) {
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
        byte[] before = world.snapshot(minX, minY, minZ, maxX - minX + 1, maxY - minY + 1, maxZ - minZ + 1);
        int matched = 0;
        int changed = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if (!from.contains(world.blockAt(x, y, z))) continue;
                    matched++;
                    if (world.setBlock(x, y, z, to)) changed++;
                }
            }
        }
        if (matched == 0) return Outcome.applied();
        if (changed == 0) return Outcome.rejected("write_failed");
        snapshots.push(new SnapshotRing.Snap(seq, "replace_blocks", minX, minY, minZ, before));
        return Outcome.applied();
    }

    private Outcome setBlock(long seq, JsonNode p) {
        JsonNode pos = p.path("pos");
        int x = pos.get(0).asInt();
        int y = pos.get(1).asInt();
        int z = pos.get(2).asInt();
        byte[] before = world.snapshot(x, y, z, 1, 1, 1);
        boolean ok = world.setBlock(x, y, z, p.path("block").asText());
        if (ok) snapshots.push(new SnapshotRing.Snap(seq, "set_block", x, y, z, before));
        return ok ? Outcome.applied() : Outcome.rejected("write_failed");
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
            var snap = snapshots.latest();
            if (snap.isEmpty()) break;
            SnapshotRing.Snap s = snap.get();
            world.restore(s.data(), s.minX(), s.minY(), s.minZ());
            reverted++;
        }
        return reverted > 0 ? Outcome.applied() : Outcome.rejected("nothing_to_undo");
    }
}
