package mcai.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RegionTransformsTest {
    private static RegionClipboard.Entry entry(int x, int y, int z, String block, Map<String, String> states) {
        return new RegionClipboard.Entry(x, y, z, block, states);
    }

    private static Map<String, String> states(String... kv) {
        Map<String, String> out = new java.util.HashMap<>();
        for (int i = 0; i < kv.length; i += 2) out.put(kv[i], kv[i + 1]);
        return out;
    }

    @Test
    void rotationSwapsDimsAndRotatesPositions() {
        assertArrayEquals(new int[]{2, 1, 3}, RegionTransforms.rotatedDims(2, 1, 3, 0));
        assertArrayEquals(new int[]{3, 1, 2}, RegionTransforms.rotatedDims(2, 1, 3, 90));
        assertArrayEquals(new int[]{3, 1, 2}, RegionTransforms.rotatedDims(2, 1, 3, 270));
        assertArrayEquals(new int[]{2, 1, 3}, RegionTransforms.rotatedDims(2, 1, 3, 180));
    }

    @Test
    void positionsRotateClockwiseAndCompose() {
        int dx = 2;
        int dz = 3;
        assertArrayEquals(new int[]{0, 5, 0}, RegionTransforms.transformPos(0, 5, 0, dx, dz, 0, 0));
        assertArrayEquals(new int[]{2, 5, 0}, RegionTransforms.transformPos(0, 5, 0, dx, dz, 90, 0));
        assertArrayEquals(new int[]{1, 5, 2}, RegionTransforms.transformPos(0, 5, 0, dx, dz, 180, 0));
        assertArrayEquals(new int[]{0, 5, 1}, RegionTransforms.transformPos(0, 5, 0, dx, dz, 270, 0));
        // 90 twice == 180; 90 four times == identity
        int[] a = RegionTransforms.transformPos(1, 5, 2, dx, dz, 90, 0);
        int[] b = RegionTransforms.transformPos(a[0], a[1], a[2], dz, dx, 90, 0);
        assertArrayEquals(new int[]{0, 5, 0}, b);
    }

    @Test
    void mirrorFlipsCoordinatesInSourceFrame() {
        assertArrayEquals(new int[]{1, 0, 0}, RegionTransforms.transformPos(0, 0, 0, 2, 3, 0, 1));
        assertArrayEquals(new int[]{0, 0, 2}, RegionTransforms.transformPos(0, 0, 0, 2, 3, 0, 2));
        // mirror first, then rotate: (0,0) -> mirror x (1,0) -> rot90 (2,1)
        assertArrayEquals(new int[]{2, 0, 1}, RegionTransforms.transformPos(0, 0, 0, 2, 3, 90, 1));
    }

    @Test
    void facingRotatesAndMirrors() {
        Map<String, String> north = states("facing", "north");
        assertEquals("east", RegionTransforms.transformStates("minecraft:oak_stairs", north, 90, 0, 0).get("facing"));
        assertEquals("south", RegionTransforms.transformStates("minecraft:oak_stairs", north, 180, 0, 0).get("facing"));
        assertEquals("west", RegionTransforms.transformStates("minecraft:oak_stairs", north, 270, 0, 0).get("facing"));
        assertEquals("north", RegionTransforms.transformStates("minecraft:oak_stairs", north, 0, 1, 0).get("facing"));
        assertEquals("south", RegionTransforms.transformStates("minecraft:oak_stairs", north, 0, 2, 0).get("facing"));
        Map<String, String> east = states("facing", "east");
        assertEquals("west", RegionTransforms.transformStates("minecraft:lever", east, 0, 1, 0).get("facing"));
        // vertical facing is unaffected by the horizontal frame change
        assertEquals("up", RegionTransforms.transformStates("minecraft:lever", states("facing", "up"), 90, 1, 0).get("facing"));
        // composition order: mirror first, then rotate (north --mirror x--> north --rot90--> east)
        assertEquals("east", RegionTransforms.transformStates("minecraft:oak_stairs", north, 90, 1, 0).get("facing"));
        assertEquals("north", RegionTransforms.transformStates("minecraft:oak_stairs", states("facing", "east"), 90, 1, 0).get("facing"));
    }

    @Test
    void logsSwapAxisOnlyOnQuarterTurns() {
        Map<String, String> x = states("axis", "x");
        assertEquals("z", RegionTransforms.transformStates("minecraft:oak_log", x, 90, 0, 0).get("axis"));
        assertEquals("x", RegionTransforms.transformStates("minecraft:oak_log", x, 180, 0, 0).get("axis"));
        assertEquals("x", RegionTransforms.transformStates("minecraft:oak_log", x, 0, 1, 0).get("axis"));
        Map<String, String> y = states("axis", "y");
        assertEquals("y", RegionTransforms.transformStates("minecraft:oak_log", y, 90, 2, 0).get("axis"));
    }

    @Test
    void stairsShapeFlipsOnlyOnMirror() {
        Map<String, String> shape = states("facing", "east", "shape", "outer_left");
        Map<String, String> rotated = RegionTransforms.transformStates("minecraft:oak_stairs", shape, 90, 0, 0);
        assertEquals("outer_left", rotated.get("shape"));
        assertEquals("south", rotated.get("facing"));
        Map<String, String> mirrored = RegionTransforms.transformStates("minecraft:oak_stairs", shape, 0, 1, 0);
        assertEquals("outer_right", mirrored.get("shape"));
        assertEquals("west", mirrored.get("facing"));
    }

    @Test
    void fenceConnectionKeysPermute() {
        Map<String, String> fence = states("north", "true", "east", "false", "south", "true", "west", "false",
            "waterlogged", "false");
        Map<String, String> right = RegionTransforms.transformStates("minecraft:oak_fence", fence, 90, 0, 0);
        assertEquals("true", right.get("east"), "north moved to east");
        assertEquals("false", right.get("south"));
        assertEquals("true", right.get("west"));
        assertEquals("false", right.get("north"));
        assertEquals("false", right.get("waterlogged"), "identity property preserved");
        Map<String, String> flipped = RegionTransforms.transformStates("minecraft:oak_fence", fence, 0, 2, 0);
        assertEquals("true", flipped.get("south"));
        assertEquals("true", flipped.get("north"));
        assertEquals("false", flipped.get("east"));
    }

    @Test
    void railShapesMap() {
        Map<String, String> ns = states("shape", "north_south");
        assertEquals("east_west", RegionTransforms.transformStates("minecraft:rail", ns, 90, 0, 0).get("shape"));
        Map<String, String> asc = states("shape", "ascending_north");
        assertEquals("ascending_east", RegionTransforms.transformStates("minecraft:powered_rail", asc, 90, 0, 0).get("shape"));
        assertEquals("ascending_north", RegionTransforms.transformStates("minecraft:rail", asc, 0, 1, 0).get("shape"),
            "mirror x flips east/west only");
        assertEquals("ascending_west", RegionTransforms.transformStates("minecraft:rail",
            states("shape", "ascending_east"), 0, 1, 0).get("shape"));
        assertEquals("ascending_south", RegionTransforms.transformStates("minecraft:rail", asc, 0, 2, 0).get("shape"));
        assertEquals("ascending_south", RegionTransforms.transformStates("minecraft:rail", asc, 180, 0, 0).get("shape"));
        assertEquals("ascending_west", RegionTransforms.transformStates("minecraft:rail",
            states("shape", "ascending_east"), 180, 0, 0).get("shape"));
    }

    @Test
    void standingRotationMaps() {
        Map<String, String> v8 = states("rotation", "8");
        assertEquals("12", RegionTransforms.transformStates("minecraft:oak_sign", v8, 90, 0, 0).get("rotation"));
        assertEquals("0", RegionTransforms.transformStates("minecraft:oak_sign", v8, 180, 0, 0).get("rotation"));
        assertEquals("8", RegionTransforms.transformStates("minecraft:oak_sign", v8, 0, 1, 0).get("rotation"));
        assertEquals("0", RegionTransforms.transformStates("minecraft:oak_sign", v8, 0, 2, 0).get("rotation"));
        assertEquals("3", RegionTransforms.transformStates("minecraft:oak_sign", states("rotation", "15"), 90, 0, 0).get("rotation"));
    }

    @Test
    void doorHingeFlipsOnMirror() {
        Map<String, String> door = states("facing", "north", "half", "upper", "hinge", "left", "open", "false");
        Map<String, String> out = RegionTransforms.transformStates("minecraft:oak_door", door, 90, 0, 0);
        assertEquals("east", out.get("facing"));
        assertEquals("left", out.get("hinge"));
        assertEquals("upper", out.get("half"));
        Map<String, String> mirrored = RegionTransforms.transformStates("minecraft:oak_door", door, 0, 2, 0);
        assertEquals("south", mirrored.get("facing"));
        assertEquals("right", mirrored.get("hinge"));
    }

    @Test
    void unknownPropertyIsRejectedNotGuessed() {
        RegionTransforms.UnsupportedState e = assertThrows(RegionTransforms.UnsupportedState.class,
            () -> RegionTransforms.transformStates("minecraft:mystery_block",
                states("mystery.property", "yes"), 90, 0, 7));
        assertEquals("minecraft:mystery_block", e.block);
        assertEquals("mystery.property", e.property);
        assertEquals(7, e.index);
        assertTrue(e.getMessage().startsWith("state_unsupported:minecraft:mystery_block:mystery.property"));
    }

    @Test
    void identityTransformCopiesStatesVerbatim() {
        Map<String, String> in = states("facing", "north", "half", "top", "waterlogged", "true");
        Map<String, String> out = RegionTransforms.transformStates("minecraft:oak_stairs", in, 0, 0, 0);
        assertEquals(in, out);
    }

    @Test
    void transformMapsEveryEntryAndReportsIndex() {
        List<RegionClipboard.Entry> entries = List.of(
            entry(0, 0, 0, "minecraft:stone", null),
            entry(1, 0, 0, "minecraft:mystery", states("weird", "1")));
        RegionTransforms.UnsupportedState e = assertThrows(RegionTransforms.UnsupportedState.class,
            () -> RegionTransforms.transform(entries, 2, 1, 1, 90, 0));
        assertEquals(1, e.index);
    }
}
