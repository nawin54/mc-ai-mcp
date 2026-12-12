package mcai.core;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Geometry and block-state mapping for paste_clipboard (rotation around +Y,
 * optional mirror in the source frame). Unsupported property transforms are
 * rejected instead of guessed; see docs/region-transforms.md.
 */
public final class RegionTransforms {
    /** Thrown when a block state property has no safe transform for the request. */
    public static final class UnsupportedState extends RuntimeException {
        public final String block;
        public final String property;
        public final int index;

        public UnsupportedState(String block, String property, int index) {
            super("state_unsupported:" + block + ":" + property + ":" + index);
            this.block = block;
            this.property = property;
            this.index = index;
        }
    }

    /** One transformed block ready to write (relative coordinates). */
    public record Cell(int x, int y, int z, String block, Map<String, String> states) {}

    private static final Set<String> IDENTITY = Set.of(
        "half", "open", "powered", "waterlogged", "up", "face", "type", "in_wall",
        "snowy", "lit", "age", "level", "distance", "persistent", "bites", "note",
        "instrument", "conditional", "delay", "locked", "attached", "disarmed",
        "drag", "natural", "stage", "occupied", "part", "eye", "has_bottle_0",
        "has_bottle_1", "has_bottle_2", "east", "north", "south", "west",
        "north_east", "north_west", "south_east", "south_west",
        "low", "tall", "bloom", "bottom", "top", "junction", "orientation");

    private static final Set<String> FACING = Set.of("north", "east", "south", "west");
    private static final Set<String> STAIR_SHAPES = Set.of(
        "straight", "inner_left", "inner_right", "outer_left", "outer_right");
    private static final Set<String> RAIL_SHAPES = Set.of(
        "north_south", "east_west", "ascending_north", "ascending_south",
        "ascending_east", "ascending_west");
    private static final List<String> DIRECTIONS = List.of("north", "east", "south", "west");

    private RegionTransforms() {}

    /** Dimensions after the rotation (90/270 swap dx/dz). */
    public static int[] rotatedDims(int dx, int dy, int dz, int rotation) {
        return rotation == 90 || rotation == 270 ? new int[]{dz, dy, dx} : new int[]{dx, dy, dz};
    }

    /** Position inside the destination box: mirror first (source frame), then rotate. */
    public static int[] transformPos(int x, int y, int z, int dx, int dz, int rotation, int mirror) {
        int mx = mirror == 1 ? dx - 1 - x : x; // mirror x: flip east/west
        int mz = mirror == 2 ? dz - 1 - z : z; // mirror z: flip north/south
        return switch (rotation) {
            case 90 -> new int[]{dz - 1 - mz, y, mx};
            case 180 -> new int[]{dx - 1 - mx, y, dz - 1 - mz};
            case 270 -> new int[]{mz, y, dx - 1 - mx};
            default -> new int[]{mx, y, mz};
        };
    }

    /** mirror: 0=none, 1=x, 2=z. Rotation must be 0/90/180/270. */
    public static List<Cell> transform(List<RegionClipboard.Entry> entries, int dx, int dy, int dz,
                                       int rotation, int mirror) {
        java.util.ArrayList<Cell> out = new java.util.ArrayList<>(entries.size());
        int index = 0;
        for (RegionClipboard.Entry e : entries) {
            int[] p = transformPos(e.x(), e.y(), e.z(), dx, dz, rotation, mirror);
            Map<String, String> states = e.states() == null
                ? null
                : transformStates(e.block(), e.states(), rotation, mirror, index);
            out.add(new Cell(p[0], p[1], p[2], e.block(), states));
            index++;
        }
        return out;
    }

    /** State map after mirror (source frame) then rotation; identity props are copied verbatim. */
    static Map<String, String> transformStates(String block, Map<String, String> states,
                                               int rotation, int mirror, int index) {
        if (states == null || states.isEmpty() || (rotation == 0 && mirror == 0)) {
            return states;
        }
        Map<String, String> out = new HashMap<>(states.size() * 2);
        for (Map.Entry<String, String> e : states.entrySet()) {
            String key = e.getKey();
            String value = e.getValue();
            if ("facing".equals(key) || "hinge".equals(key)) {
                out.put(key, transformFacing(key, value, rotation, mirror, block, index));
            } else if ("axis".equals(key)) {
                out.put(key, transformAxis(value, rotation));
            } else if ("rotation".equals(key)) {
                out.put(key, transformRotation(value, rotation, mirror));
            } else if ("shape".equals(key)) {
                out.put(key, transformShape(block, value, rotation, mirror, index));
            } else if ("north".equals(key) || "east".equals(key) || "south".equals(key) || "west".equals(key)) {
                // mirror in the source frame first, then rotate (same order as positions)
                String mirrored = mirrorDirection(key, mirror);
                out.put(rotateDirection(mirrored, rotation), value);
            } else if (IDENTITY.contains(key)) {
                out.put(key, value);
            } else {
                throw new UnsupportedState(block, key, index);
            }
        }
        return out;
    }

    private static String transformFacing(String key, String value, int rotation, int mirror,
                                          String block, int index) {
        String v = value.toLowerCase(Locale.ROOT);
        if (!FACING.contains(v)) {
            // up/down (and hinge values) are unaffected by a horizontal frame change
            if ("facing".equals(key) && ("up".equals(v) || "down".equals(v))) return v;
            if ("hinge".equals(key) && ("left".equals(v) || "right".equals(v))) {
                if (mirror != 0) return "left".equals(v) ? "right" : "left";
                return v;
            }
            throw new UnsupportedState(block, key, index);
        }
        return rotateDirection(mirrorDirection(v, mirror), rotation);
    }

    private static String transformAxis(String value, int rotation) {
        String v = value.toLowerCase(Locale.ROOT);
        if (!"x".equals(v) && !"y".equals(v) && !"z".equals(v)) return v;
        if (rotation == 90 || rotation == 270) {
            if ("x".equals(v)) return "z";
            if ("z".equals(v)) return "x";
        }
        return v;
    }

    private static String transformRotation(String value, int rotation, int mirror) {
        int v;
        try {
            v = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return value;
        }
        v = ((v % 16) + 16) % 16;
        if (mirror == 1) v = (16 - v) % 16;        // mirror x: angle negates
        else if (mirror == 2) v = (8 - v + 16) % 16; // mirror z: 180 - angle
        v = (v + rotation / 90 * 4) % 16;
        return Integer.toString(v);
    }

    private static String transformShape(String block, String value, int rotation, int mirror, int index) {
        String v = value.toLowerCase(Locale.ROOT);
        if (STAIR_SHAPES.contains(v)) {
            if (mirror == 0) return v;
            return switch (v) {
                case "inner_left" -> "inner_right";
                case "inner_right" -> "inner_left";
                case "outer_left" -> "outer_right";
                case "outer_right" -> "outer_left";
                default -> v;
            };
        }
        if (RAIL_SHAPES.contains(v)) {
            String cur = v;
            if (mirror == 1) {
                if ("ascending_east".equals(cur)) cur = "ascending_west";
                else if ("ascending_west".equals(cur)) cur = "ascending_east";
            } else if (mirror == 2) {
                if ("ascending_north".equals(cur)) cur = "ascending_south";
                else if ("ascending_south".equals(cur)) cur = "ascending_north";
            }
            if (rotation == 180) {
                if ("ascending_north".equals(cur)) cur = "ascending_south";
                else if ("ascending_south".equals(cur)) cur = "ascending_north";
                else if ("ascending_east".equals(cur)) cur = "ascending_west";
                else if ("ascending_west".equals(cur)) cur = "ascending_east";
            } else if (rotation == 90 || rotation == 270) {
                cur = switch (cur) {
                    case "north_south" -> "east_west";
                    case "east_west" -> "north_south";
                    case "ascending_north" -> "ascending_east";
                    case "ascending_east" -> "ascending_south";
                    case "ascending_south" -> "ascending_west";
                    case "ascending_west" -> "ascending_north";
                    default -> cur;
                };
            }
            return cur;
        }
        throw new UnsupportedState(block, "shape", index);
    }

    private static String rotateDirection(String dir, int rotation) {
        int i = DIRECTIONS.indexOf(dir);
        if (i < 0) return dir;
        return DIRECTIONS.get((i + rotation / 90) % 4);
    }

    private static String mirrorDirection(String dir, int mirror) {
        if (mirror == 1) {
            return "east".equals(dir) ? "west" : "west".equals(dir) ? "east" : dir;
        }
        if (mirror == 2) {
            return "north".equals(dir) ? "south" : "south".equals(dir) ? "north" : dir;
        }
        return dir;
    }
}
