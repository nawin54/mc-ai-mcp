package mcai.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OpExecutorTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private OpExecutor executor(FakeWorldOps world, Path dir) {
        return new OpExecutor(world, new SnapshotRing(8), new TemplateStore(dir));
    }

    private static JsonNode op(String type, String payloadJson) throws Exception {
        return MAPPER.readTree("{\"seq\":1,\"type\":\"" + type + "\",\"payload\":" + payloadJson + "}");
    }

    @Test
    void fillBoxWritesAndUndoRestores(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        assertTrue(ex.apply(op("fill_box",
            "{\"box\":{\"min\":[0,0,0],\"max\":[1,0,1]},\"block\":\"minecraft:stone\"}")).ok());
        assertEquals("minecraft:stone", world.blockAt(1, 0, 1));
        assertTrue(ex.apply(op("undo_last", "{}")).ok());
        assertEquals("minecraft:air", world.blockAt(1, 0, 1));
    }

    @Test
    void clearFoundationRespectsDepth(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        ex.apply(op("fill_box",
            "{\"box\":{\"min\":[0,0,0],\"max\":[1,1,1]},\"block\":\"minecraft:stone\"}"));
        assertTrue(ex.apply(op("clear_foundation",
            "{\"region\":{\"min\":[0,0,0],\"max\":[1,1,1]},\"depth\":1}")).ok());
        assertEquals("minecraft:air", world.blockAt(0, 1, 0));
        assertEquals("minecraft:stone", world.blockAt(0, 0, 0));
    }

    @Test
    void replaceBlocksSwapsOnlyMatchingTypesAndUndoRestores(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        world.setBlock(0, 0, 0, "minecraft:grass_block");
        world.setBlock(1, 0, 0, "minecraft:stone");
        assertTrue(ex.apply(op("replace_blocks",
            "{\"box\":{\"min\":[0,0,0],\"max\":[1,0,0]},"
                + "\"from\":[\"minecraft:grass_block\"],\"to\":\"minecraft:dirt\"}")).ok());
        assertEquals("minecraft:dirt", world.blockAt(0, 0, 0));
        assertEquals("minecraft:stone", world.blockAt(1, 0, 0));
        assertTrue(ex.apply(op("undo_last", "{}")).ok());
        assertEquals("minecraft:grass_block", world.blockAt(0, 0, 0));
    }

    @Test
    void replaceBlocksWithNoMatchesIsNoOp(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        world.setBlock(0, 0, 0, "minecraft:stone");
        assertTrue(ex.apply(op("replace_blocks",
            "{\"box\":{\"min\":[0,0,0],\"max\":[0,0,0]},"
                + "\"from\":\"minecraft:grass_block\",\"to\":\"minecraft:dirt\"}")).ok());
        assertEquals("minecraft:stone", world.blockAt(0, 0, 0));
        assertFalse(ex.apply(op("undo_last", "{}")).ok(), "no-op must not push a snapshot");
    }

    @Test
    void cloneRegionCopiesBlocks(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        world.setBlock(0, 0, 0, "minecraft:stone");
        assertTrue(ex.apply(op("clone_region",
            "{\"src\":{\"min\":[0,0,0],\"max\":[0,0,0]},\"dst\":[5,0,5]}")).ok());
        assertEquals("minecraft:stone", world.blockAt(5, 0, 5));
    }

    @Test
    void saveAndPasteTemplate(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        world.setBlock(0, 0, 0, "minecraft:stone");
        assertTrue(ex.apply(op("save_template",
            "{\"name\":\"shed\",\"region\":{\"min\":[0,0,0],\"max\":[0,0,0]}}")).ok());
        assertTrue(ex.apply(op("paste_template",
            "{\"template\":\"shed\",\"anchor\":[9,0,9]}")).ok());
        assertEquals("minecraft:stone", world.blockAt(9, 0, 9));
    }

    @Test
    void pasteUnknownTemplateRejected(@TempDir Path dir) throws Exception {
        OpExecutor ex = executor(new FakeWorldOps(), dir);
        OpExecutor.Outcome out = ex.apply(op("paste_template",
            "{\"template\":\"nope\",\"anchor\":[0,0,0]}"));
        assertFalse(out.ok());
        assertEquals("unknown_template", out.reason());
    }
}
