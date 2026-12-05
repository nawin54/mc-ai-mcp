package mcai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import org.junit.jupiter.api.Test;

class BoundsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void containsIsInclusive() {
        Bounds outer = new Bounds(0, 0, 0, 8, 4, 8);
        assertTrue(outer.contains(new Bounds(0, 0, 0, 8, 4, 8)));
        assertTrue(outer.contains(Bounds.ofCorners(0, 0, 0, 7, 3, 7)));
        assertFalse(outer.contains(Bounds.ofCorners(0, 0, 0, 8, 0, 0)));
    }

    @Test
    void intersectsAndVolume() {
        Bounds a = new Bounds(0, 0, 0, 4, 4, 4);
        Bounds b = new Bounds(3, 3, 3, 4, 4, 4);
        Bounds c = new Bounds(10, 10, 10, 1, 1, 1);
        assertTrue(a.intersects(b));
        assertFalse(a.intersects(c));
        assertEquals(64L, a.volume());
    }

    @Test
    void rejectsFillOutsideExtent() throws IOException {
        Bounds extent = new Bounds(0, 64, 0, 16, 8, 16);
        Op op = new Op(1, Op.OpType.FILL_BOX, MAPPER.readTree(
            "{\"min\":[0,64,0],\"max\":[20,64,0],\"block\":\"minecraft:stone\"}"));
        OpValidator.Result r = new OpValidator(100_000).validate(op, extent);
        assertFalse(r.ok());
        assertEquals("out_of_extent", r.rejectCode().orElseThrow());
    }

    @Test
    void rejectsOpTooLarge() throws IOException {
        Bounds extent = new Bounds(0, 64, 0, 64, 64, 64);
        Op op = new Op(1, Op.OpType.FILL_BOX, MAPPER.readTree(
            "{\"min\":[0,64,0],\"max\":[63,64,63],\"block\":\"minecraft:stone\"}"));
        OpValidator.Result r = new OpValidator(256).validate(op, extent);
        assertFalse(r.ok());
        assertEquals("op_too_large", r.rejectCode().orElseThrow());
    }

    @Test
    void acceptsInExtentOp() throws IOException {
        Bounds extent = new Bounds(0, 64, 0, 16, 8, 16);
        Op op = new Op(1, Op.OpType.FILL_BOX, MAPPER.readTree(
            "{\"min\":[0,64,0],\"max\":[3,64,3],\"block\":\"minecraft:stone\"}"));
        assertTrue(new OpValidator(1000).validate(op, extent).ok());
    }
}
