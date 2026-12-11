package mcai.core.control;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Server-side layout planner (parity with the TS computePlan in
 * mcp-server/src/tools/planLayout.ts): deterministic hotel-style ops without
 * execution. Fit rules, op order and estimates must match the TS side 1:1.
 * Returns {ok:true, ops, summary} or {ok:false, code:"fit", error, suggestions}.
 */
public final class PlanLayout {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int WINDOW_MAX_OPENINGS = 32;
    private static final int WINDOW_W = 1;
    private static final int WINDOW_H = 2;
    private static final int OPS_MAX = 256;

    /** Advisory envelope for one plan (the pre-v0.13 hard maxima); confirm to exceed. */
    private static final int REC_FOOTPRINT = 256;
    private static final int REC_FLOORS = 64;
    private static final int REC_FLOOR_HEIGHT = 16;
    private static final int REC_CORRIDOR = 16;
    private static final int REC_ROOM = 64;
    private static final int REC_WINDOW_SPACING = 32;
    private static final int REC_STAIR = 32;
    private static final long REC_BLOCKS = 300_000L;

    /** Hard ceiling enforced by the compute; confirm cannot bypass. */
    private static final int HARD_FOOTPRINT = 1024;
    private static final int HARD_FLOORS = 256;
    private static final int HARD_FLOOR_HEIGHT = 32;
    private static final int HARD_CORRIDOR = 64;
    private static final int HARD_ROOM = 256;
    private static final int HARD_WINDOW_SPACING = 64;
    private static final int HARD_STAIR = 128;
    private static final long HARD_BLOCKS = 2_000_000L;

    private static final String CONFIRM_ADVICE =
        "Ask the user whether a build this large is intended before proceeding. Re-call with confirm:true "
        + "to build it anyway, or reduce the params to the recommended envelope (footprint<=256/side, "
        + "floors<=64, floor_height<=16, corridor_width<=16, room<=64, window_spacing<=32, stair<=32, "
        + "blocks_estimate<=300000).";

    private PlanLayout() {}

    /** One window/door opening; matches the wall_run opening shape. */
    private record Opening(int offset, int width, int height, String type) {}

    private static ObjectNode fail(String error, ObjectNode suggestions) {
        ObjectNode out = MAPPER.createObjectNode();
        out.put("ok", false);
        out.put("code", "fit");
        out.put("error", error);
        if (suggestions != null && !suggestions.isEmpty()) out.set("suggestions", suggestions);
        return out;
    }

    private static ObjectNode tooLarge(String error, Long blocksEstimate) {
        ObjectNode out = MAPPER.createObjectNode();
        out.put("ok", false);
        out.put("code", "too_large");
        out.put("error", error);
        if (blocksEstimate != null) out.put("blocks_estimate", blocksEstimate);
        return out;
    }

    private static ObjectNode needsConfirmation(ArrayNode beyond, long blocksEstimate) {
        ObjectNode out = MAPPER.createObjectNode();
        out.put("ok", false);
        out.put("code", "needs_confirmation");
        out.put("error", "plan exceeds recommended limits; re-call with confirm:true to proceed or reduce the parameters");
        out.set("beyond", beyond);
        out.put("blocks_estimate", blocksEstimate);
        out.put("advice", CONFIRM_ADVICE);
        return out;
    }

    private static void addBeyond(ArrayNode beyond, String param, long value, long recommended) {
        if (value > recommended) {
            ObjectNode o = beyond.addObject();
            o.put("param", param);
            o.put("value", value);
            o.put("recommended", recommended);
        }
    }

    private static void arr(ArrayNode a, int... v) {
        for (int x : v) a.add(x);
    }

    private static ObjectNode floorSlab(int x0, int y, int z0, int x1, int z1, String material) {
        ObjectNode o = MAPPER.createObjectNode();
        o.put("op", "floor_slab");
        ObjectNode b = o.putObject("box");
        arr(b.putArray("min"), x0, y, z0);
        arr(b.putArray("max"), x1, y, z1);
        o.put("material", material);
        return o;
    }

    private static ObjectNode wallRun(int fx, int fy, int fz, int tx, int tz, String axis,
                                      int height, String material, java.util.List<Opening> openings) {
        ObjectNode o = MAPPER.createObjectNode();
        o.put("op", "wall_run");
        ArrayNode from = o.putArray("from");
        arr(from, fx, fy, fz);
        ArrayNode to = o.putArray("to");
        arr(to, tx, fy, tz);
        o.put("axis", axis);
        o.put("height", height);
        o.put("material", material);
        if (openings != null && !openings.isEmpty()) {
            ArrayNode arr = o.putArray("openings");
            for (Opening op : openings) {
                ObjectNode h = arr.addObject();
                h.put("offset", op.offset());
                h.put("width", op.width());
                h.put("height", op.height());
                h.put("type", op.type());
            }
        }
        return o;
    }

    private static int openingsVolume(java.util.List<Opening> openings) {
        if (openings == null) return 0;
        int n = 0;
        for (Opening o : openings) n += o.width() * o.height();
        return n;
    }

    private static long wallVolume(int length, int height, java.util.List<Opening> openings) {
        return (long) length * height - openingsVolume(openings);
    }

    /** Even window offsets along a wall of `length`, skipping the door span when given. */
    private static java.util.List<Opening> windows(int length, int spacing, int doorStart, int doorW) {
        java.util.List<Opening> out = new java.util.ArrayList<>();
        for (int o = 1; o <= length - 2; o += spacing) {
            if (doorW > 0 && o >= doorStart && o <= doorStart + doorW - 1) continue;
            out.add(new Opening(o, WINDOW_W, WINDOW_H, "window"));
        }
        return out;
    }

    public static ObjectNode build(JsonNode a) {
        JsonNode origin = a.path("origin");
        if (!origin.isArray() || origin.size() != 3) return fail("origin must be [x,y,z]", null);
        int ox = origin.get(0).asInt();
        int oy = origin.get(1).asInt();
        int oz = origin.get(2).asInt();
        int dx = a.path("footprint").path("dx").asInt(0);
        int dz = a.path("footprint").path("dz").asInt(0);
        int floors = a.path("floors").asInt(0);
        int fh = a.path("floor_height").asInt(0);
        String mWall = a.path("materials").path("wall").asText("");
        String mFloor = a.path("materials").path("floor").asText("");
        String mCol = a.path("materials").path("column").asText(mWall);
        int cw = a.path("corridor_width").asInt(0);
        int rdx = a.path("room").path("dx").asInt(0);
        int rdz = a.path("room").path("dz").asInt(0);
        int spacing = a.path("window_spacing").asInt(3);
        boolean hasSpacing = a.has("window_spacing");
        int doorW = a.path("door").path("w").asInt(1);
        int doorH = a.path("door").path("h").asInt(2);
        boolean roof = a.path("roof").asBoolean(false);
        boolean confirm = a.path("confirm").asBoolean(false);

        JsonNode sc = a.path("stair_core");
        boolean hasStair = sc.isObject() && sc.has("position");
        int sdx = sc.path("dx").asInt(0);
        int sdz = sc.path("dz").asInt(0);

        java.util.List<String> hard = new java.util.ArrayList<>();
        if (dx > HARD_FOOTPRINT) hard.add("footprint.dx=" + dx + " (max " + HARD_FOOTPRINT + ")");
        if (dz > HARD_FOOTPRINT) hard.add("footprint.dz=" + dz + " (max " + HARD_FOOTPRINT + ")");
        if (floors > HARD_FLOORS) hard.add("floors=" + floors + " (max " + HARD_FLOORS + ")");
        if (fh > HARD_FLOOR_HEIGHT) hard.add("floor_height=" + fh + " (max " + HARD_FLOOR_HEIGHT + ")");
        if (cw > HARD_CORRIDOR) hard.add("corridor_width=" + cw + " (max " + HARD_CORRIDOR + ")");
        if (rdx > HARD_ROOM) hard.add("room.dx=" + rdx + " (max " + HARD_ROOM + ")");
        if (rdz > HARD_ROOM) hard.add("room.dz=" + rdz + " (max " + HARD_ROOM + ")");
        if (hasSpacing && spacing > HARD_WINDOW_SPACING) {
            hard.add("window_spacing=" + spacing + " (max " + HARD_WINDOW_SPACING + ")");
        }
        if (hasStair && sdx > HARD_STAIR) hard.add("stair_core.dx=" + sdx + " (max " + HARD_STAIR + ")");
        if (hasStair && sdz > HARD_STAIR) hard.add("stair_core.dz=" + sdz + " (max " + HARD_STAIR + ")");
        if (!hard.isEmpty()) {
            return tooLarge("plan exceeds hard limits: " + String.join(", ", hard)
                + "; confirm cannot bypass - split the build or reduce the parameters", null);
        }

        if (dx <= 0 || dz <= 0) return fail("footprint dx/dz must be positive", null);
        if (floors < 1) return fail("floors must be >= 1", null);
        if (fh < 1) return fail("floor_height must be >= 1", null);
        if (cw < 1 || rdx < 1 || rdz < 1) return fail("corridor_width/room must be positive", null);
        if (spacing < 1) return fail("window_spacing must be >= 1", null);
        if (doorW < 1 || doorH < 1) return fail("door w/h must be >= 1", null);
        if (mWall.isEmpty()) return fail("materials.wall is required", null);
        if (mFloor.isEmpty()) return fail("materials.floor is required", null);

        int ix = dx - 2;
        int iz = dz - 2;
        if (ix < 3 || iz < 3) {
            ObjectNode sug = MAPPER.createObjectNode().put("footprint_dx", 5).put("footprint_dz", 5);
            return fail("footprint " + dx + "x" + dz + " leaves interior " + ix + "x" + iz + "; need at least 5x5", sug);
        }
        if (fh < 3) return fail("floor_height " + fh + " must be >= 3 (door/window rows)",
            MAPPER.createObjectNode().put("floor_height", 3));
        if (doorH > fh) return fail("door height " + doorH + " exceeds floor_height " + fh,
            MAPPER.createObjectNode().put("floor_height", doorH));
        if (doorW > rdx) return fail("door width " + doorW + " wider than room.dx " + rdx,
            MAPPER.createObjectNode().put("room_dx", doorW));

        int needZ = cw + 2 * rdz;
        if (iz != needZ) {
            ObjectNode sug = MAPPER.createObjectNode().put("footprint_dz", needZ + 2);
            int altRoom = (iz - cw) / 2;
            boolean altOk = (iz - cw) % 2 == 0 && altRoom >= 2;
            if (altOk) sug.put("room_dz", altRoom);
            if (dz > REC_FOOTPRINT) sug.put("compose", "split along z into segments with footprint.dz<=256");
            return fail("interior depth " + iz + " must equal corridor_width " + cw + " + 2*room.dz " + rdz + " = " + needZ
                + " (suggest footprint.dz=" + (needZ + 2) + (altOk ? " or room.dz=" + altRoom : "") + ")", sug);
        }

        int cols = ix / rdx;
        if (cols < 1) {
            ObjectNode sug = MAPPER.createObjectNode().put("room_dx", ix).put("footprint_dx", rdx + 2);
            if (dx > REC_FOOTPRINT) sug.put("compose", "split along x into segments with footprint.dx<=256");
            return fail("interior width " + ix + " fits no room of " + rdx, sug);
        }
        if (cols > WINDOW_MAX_OPENINGS) {
            ObjectNode sug = MAPPER.createObjectNode().put("room_dx", (int) Math.ceil((double) ix / WINDOW_MAX_OPENINGS));
            if (dx > REC_FOOTPRINT) sug.put("compose", "split along x into segments with footprint.dx<=256");
            return fail("interior width " + ix + " fits " + cols + " rooms; corridor walls allow <= " + WINDOW_MAX_OPENINGS + " doors", sug);
        }

        int doorStart = (dx - doorW) / 2;
        java.util.List<Opening> frontWin = windows(dx, spacing, -1, 0);
        java.util.List<Opening> frontWinGround = windows(dx, spacing, doorStart, doorW);
        java.util.List<Opening> sideWin = windows(dz, spacing, -1, 0);
        if (frontWin.size() > WINDOW_MAX_OPENINGS) {
            ObjectNode sug = MAPPER.createObjectNode().put("window_spacing",
                (int) Math.ceil((double) (dx - 2) / WINDOW_MAX_OPENINGS));
            if (dx > REC_FOOTPRINT) sug.put("compose", "split along x into segments with footprint.dx<=256");
            return fail("front wall windows " + frontWin.size() + " exceed " + WINDOW_MAX_OPENINGS, sug);
        }
        if (sideWin.size() > WINDOW_MAX_OPENINGS) {
            ObjectNode sug = MAPPER.createObjectNode().put("window_spacing",
                (int) Math.ceil((double) (dz - 2) / WINDOW_MAX_OPENINGS));
            if (dz > REC_FOOTPRINT) sug.put("compose", "split along z into segments with footprint.dz<=256");
            return fail("side wall windows " + sideWin.size() + " exceed " + WINDOW_MAX_OPENINGS, sug);
        }

        int ix0 = ox + 1;
        int ix1 = ox + dx - 2;
        int iz0 = oz + 1;
        int iz1 = oz + dz - 2;
        int cz0 = oz + 1 + rdz;
        int cz1 = cz0 + cw - 1;

        String stairPos = sc.path("position").asText("");
        if (hasStair && !(stairPos.equals("nw") || stairPos.equals("ne") || stairPos.equals("sw") || stairPos.equals("se"))) {
            return fail("stair_core.position must be nw|ne|sw|se", null);
        }
        int sx0 = 0;
        int sz0 = 0;
        boolean northRow = false;
        boolean west = false;
        if (hasStair) {
            if (sdx > ix) return fail("stair_core.dx " + sdx + " exceeds interior width " + ix,
                MAPPER.createObjectNode().put("stair_dx", ix));
            if (sdz > iz) return fail("stair_core.dz " + sdz + " exceeds interior depth " + iz,
                MAPPER.createObjectNode().put("stair_dz", iz));
            if (sdz > rdz) return fail("stair_core.dz " + sdz + " must fit inside one room row (room.dz " + rdz + ")",
                MAPPER.createObjectNode().put("stair_dz", rdz));
            northRow = stairPos.charAt(0) == 'n';
            west = stairPos.charAt(1) == 'w';
            sx0 = west ? ix0 : ix1 - sdx + 1;
            sz0 = northRow ? iz0 : iz1 - sdz + 1;
        }
        int sx1 = sx0 + sdx - 1;
        int sz1 = sz0 + sdz - 1;

        int skipped = 0;
        boolean[][] roomExists = new boolean[2][cols]; // row 0 = north
        for (int row = 0; row < 2; row++) {
            int zLo = row == 0 ? iz0 : cz1 + 1;
            int zHi = row == 0 ? cz0 - 1 : iz1;
            for (int i = 0; i < cols; i++) {
                int xLo = ix0 + i * rdx;
                int xHi = xLo + rdx - 1;
                boolean hit = hasStair && !(xHi < sx0 || sx1 < xLo || zHi < sz0 || sz1 < zLo);
                roomExists[row][i] = !hit;
                if (hit) skipped++;
            }
        }
        int roomsPerFloor = 2 * cols - skipped;
        if (roomsPerFloor < 1) {
            ObjectNode sug = MAPPER.createObjectNode().put("stair_dx", 2).put("stair_dz", 2);
            return fail("stair_core removes every room slot", sug);
        }

        java.util.List<Opening> corridorDoors = new java.util.ArrayList<>();
        for (int i = 0; i < cols; i++) {
            corridorDoors.add(new Opening(i * rdx + (rdx - doorW) / 2, doorW, doorH, "door"));
        }
        java.util.List<Opening> frontGround = new java.util.ArrayList<>(frontWinGround);
        frontGround.add(new Opening(doorStart, doorW, doorH, "door"));
        frontGround.sort((p, q) -> Integer.compare(p.offset(), q.offset()));

        // Analytic block estimate computed BEFORE any op generation or advisory/ops gating.
        long blocksEstimate = 0;
        for (int f = 0; f < floors; f++) {
            blocksEstimate += (long) dx * dz;
            blocksEstimate += wallVolume(dx, fh, f == 0 ? frontGround : frontWin);
            blocksEstimate += wallVolume(dx, fh, frontWin);
            blocksEstimate += wallVolume(dz, fh, sideWin);
            blocksEstimate += wallVolume(dz, fh, sideWin);
            blocksEstimate += wallVolume(ix, fh, corridorDoors);
            blocksEstimate += wallVolume(ix, fh, corridorDoors);
            for (int row = 0; row < 2; row++) {
                int zLo = row == 0 ? iz0 : cz1 + 1;
                int zHi = row == 0 ? cz0 - 1 : iz1;
                for (int b = 1; b < cols; b++) {
                    int x = ix0 + b * rdx;
                    boolean inStair = hasStair && northRow == (row == 0) && x >= sx0 && x <= sx1;
                    if (inStair) continue;
                    blocksEstimate += wallVolume(zHi - zLo + 1, fh, null);
                }
            }
            if (hasStair) {
                blocksEstimate += wallVolume(sz1 - sz0 + 1, fh, null);
                int faceZ = northRow ? cz0 - 1 : cz1 + 1;
                int faceAt = northRow ? sz1 + 1 : sz0 - 1;
                if (faceAt != faceZ) {
                    blocksEstimate += wallVolume(sdx, fh,
                        java.util.List.of(new Opening((sdx - 1) / 2, 1, doorH, "door")));
                }
            }
            blocksEstimate += 4L * fh;
        }
        if (roof) blocksEstimate += (long) dx * dz;

        if (blocksEstimate > HARD_BLOCKS) {
            return tooLarge("plan needs " + blocksEstimate + " blocks > hard limit " + HARD_BLOCKS
                + "; confirm cannot bypass - split the build into smaller plans", blocksEstimate);
        }

        ArrayNode beyond = MAPPER.createArrayNode();
        addBeyond(beyond, "footprint.dx", dx, REC_FOOTPRINT);
        addBeyond(beyond, "footprint.dz", dz, REC_FOOTPRINT);
        addBeyond(beyond, "floors", floors, REC_FLOORS);
        addBeyond(beyond, "floor_height", fh, REC_FLOOR_HEIGHT);
        addBeyond(beyond, "corridor_width", cw, REC_CORRIDOR);
        addBeyond(beyond, "room.dx", rdx, REC_ROOM);
        addBeyond(beyond, "room.dz", rdz, REC_ROOM);
        if (hasSpacing) addBeyond(beyond, "window_spacing", spacing, REC_WINDOW_SPACING);
        if (hasStair) {
            addBeyond(beyond, "stair_core.dx", sdx, REC_STAIR);
            addBeyond(beyond, "stair_core.dz", sdz, REC_STAIR);
        }
        addBeyond(beyond, "blocks_estimate", blocksEstimate, REC_BLOCKS);

        if (beyond.size() > 0 && !confirm) return needsConfirmation(beyond, blocksEstimate);

        ArrayNode ops = MAPPER.createArrayNode();
        long blocks = 0;
        for (int f = 0; f < floors; f++) {
            int y = oy + f * fh;
            ops.add(floorSlab(ox, y, oz, ox + dx - 1, oz + dz - 1, mFloor));
            blocks += (long) dx * dz;

            java.util.List<Opening> frontOpenings = f == 0 ? frontGround : frontWin;
            ops.add(wallRun(ox, y, oz, ox + dx - 1, oz, "x", fh, mWall, frontOpenings));
            blocks += wallVolume(dx, fh, frontOpenings);
            ops.add(wallRun(ox, y, oz + dz - 1, ox + dx - 1, oz + dz - 1, "x", fh, mWall, frontWin));
            blocks += wallVolume(dx, fh, frontWin);
            ops.add(wallRun(ox, y, oz, ox, oz + dz - 1, "z", fh, mWall, sideWin));
            blocks += wallVolume(dz, fh, sideWin);
            ops.add(wallRun(ox + dx - 1, y, oz, ox + dx - 1, oz + dz - 1, "z", fh, mWall, sideWin));
            blocks += wallVolume(dz, fh, sideWin);

            ops.add(wallRun(ix0, y, cz0 - 1, ix1, cz0 - 1, "x", fh, mWall, corridorDoors));
            blocks += wallVolume(ix, fh, corridorDoors);
            ops.add(wallRun(ix0, y, cz1 + 1, ix1, cz1 + 1, "x", fh, mWall, corridorDoors));
            blocks += wallVolume(ix, fh, corridorDoors);

            for (int row = 0; row < 2; row++) {
                int zLo = row == 0 ? iz0 : cz1 + 1;
                int zHi = row == 0 ? cz0 - 1 : iz1;
                for (int b = 1; b < cols; b++) {
                    int x = ix0 + b * rdx;
                    boolean inStair = hasStair && northRow == (row == 0) && x >= sx0 && x <= sx1;
                    if (inStair) continue;
                    ops.add(wallRun(x, y, zLo, x, zHi, "z", fh, mWall, null));
                    blocks += wallVolume(zHi - zLo + 1, fh, null);
                }
            }

            if (hasStair) {
                int sideX = west ? sx1 + 1 : sx0 - 1;
                ops.add(wallRun(sideX, y, sz0, sideX, sz1, "z", fh, mWall, null));
                blocks += wallVolume(sz1 - sz0 + 1, fh, null);
                int faceZ = northRow ? cz0 - 1 : cz1 + 1;
                int faceAt = northRow ? sz1 + 1 : sz0 - 1;
                if (faceAt != faceZ) {
                    java.util.List<Opening> stairDoor = java.util.List.of(new Opening((sdx - 1) / 2, 1, doorH, "door"));
                    ops.add(wallRun(sx0, y, faceAt, sx1, faceAt, "x", fh, mWall, stairDoor));
                    blocks += wallVolume(sdx, fh, stairDoor);
                }
            }

            int[][] corners = {{ox, oz}, {ox + dx - 1, oz}, {ox, oz + dz - 1}, {ox + dx - 1, oz + dz - 1}};
            for (int[] c : corners) {
                ObjectNode col = MAPPER.createObjectNode();
                col.put("op", "fill_box");
                ObjectNode box = col.putObject("box");
                arr(box.putArray("min"), c[0], y, c[1]);
                arr(box.putArray("max"), c[0], y + fh - 1, c[1]);
                col.put("block", mCol);
                ops.add(col);
                blocks += fh;
            }
        }

        if (roof) {
            int y = oy + floors * fh;
            ops.add(floorSlab(ox, y, oz, ox + dx - 1, oz + dz - 1, mFloor));
            blocks += (long) dx * dz;
        }

        ObjectNode out = MAPPER.createObjectNode();
        out.put("ok", true);
        int total = ops.size();
        int batches = (total + OPS_MAX - 1) / OPS_MAX;
        if (total <= OPS_MAX) {
            out.set("ops", ops);
        } else {
            ArrayNode opsBatches = out.putArray("ops_batches");
            for (int i = 0; i < total; i += OPS_MAX) {
                ArrayNode b = MAPPER.createArrayNode();
                for (int j = i; j < Math.min(total, i + OPS_MAX); j++) b.add(ops.get(j));
                opsBatches.add(b);
            }
        }
        ObjectNode summary = out.putObject("summary");
        summary.put("floors", floors);
        summary.put("floor_height", fh);
        summary.put("columns_per_row", cols);
        summary.put("rooms_per_floor", roomsPerFloor);
        summary.put("total_rooms", roomsPerFloor * floors);
        summary.put("rooms_skipped_for_stair", skipped);
        summary.put("corridor_width", cw);
        summary.put("height", floors * fh + (roof ? 1 : 0));
        summary.put("ops_count", total);
        summary.put("batches", batches);
        summary.put("blocks_estimate", blocks);
        if (beyond.size() > 0) out.set("warnings", beyond);
        return out;
    }
}
