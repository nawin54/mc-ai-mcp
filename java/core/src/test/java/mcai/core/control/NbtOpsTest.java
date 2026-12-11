package mcai.core.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

class NbtOpsTest {

    @Test
    void sizeCapUsesUtf8Bytes() {
        String ok = "{CustomName:\"" + "a".repeat(1000) + "\"}";
        NbtOps.checkSize(ok);
        String big = "{CustomName:\"" + "a".repeat(NbtOps.MAX_SNBT_BYTES) + "\"}";
        NbtOps.NbtError e = assertThrows(NbtOps.NbtError.class, () -> NbtOps.checkSize(big));
        assertEquals("nbt_too_large", e.code());
        assertThrows(NbtOps.NbtError.class, () -> NbtOps.checkSize(""));
    }

    @Test
    void depthCapCountsCompoundsAndLists() {
        // depth 1 outer + 29 nested = 30 <= 32
        assertEquals(30, NbtOps.maxDepth(nest(30)));
        NbtOps.checkDepth(nest(30));
        NbtOps.checkDepth(nest(32));
        // depth 1 + 32 nested = 33 > cap
        NbtOps.NbtError e = assertThrows(NbtOps.NbtError.class, () -> NbtOps.checkDepth(nest(33)));
        assertEquals("nbt_too_deep", e.code());
        // quoted braces do not count
        assertEquals(1, NbtOps.maxDepth("{CustomName:\"{[{{{}\"}"));
    }

    private static String nest(int levels) {
        StringBuilder sb = new StringBuilder("{a:");
        sb.append("{a:".repeat(levels - 1));
        sb.append("1");
        sb.append("}".repeat(levels));
        return sb.toString();
    }

    @Test
    void topLevelKeysHandleQuotesListsAndArrays() {
        Set<String> keys = NbtOps.topLevelKeys(
            "{CustomName:'{\"text\":\"hi\"}', NoAI:1b, Attributes:[{Name:\"generic.max_health\",Base:20.0d}],"
                + " \"weird key\":\"a, b}\", Item:{id:\"minecraft:stone\",count:3}}");
        assertTrue(keys.contains("CustomName"));
        assertTrue(keys.contains("NoAI"));
        assertTrue(keys.contains("Attributes"));
        assertTrue(keys.contains("weird key"));
        assertTrue(keys.contains("Item"));
        assertEquals(5, keys.size());
        assertTrue(NbtOps.topLevelKeys("not-a-compound").isEmpty());
    }

    @Test
    void allowlistRejectsKeysOutsideThePlanList() {
        assertNull(NbtOps.allowlistViolation("{CustomName:\"Cow\", NoAI:1b, Silent:0b, Attributes:[]}"));
        assertNull(NbtOps.allowlistViolation("{Item:{id:\"minecraft:diamond\"}, PersistenceRequired:1b}"));
        String violation = NbtOps.allowlistViolation("{CustomName:\"Cow\", Health:5f}");
        assertTrue(violation != null && violation.contains("Health"));
        assertTrue(NbtOps.allowlistViolation("{Motion:[0.0d,1.0d,0.0d]}") != null);
    }

    @Test
    void alwaysDeniedKeysCoverCommandsClickEventsAndSelectors() {
        assertNull(NbtOps.deniedKeyViolation("{CustomName:\"Cow\", NoAI:1b}"));
        assertTrue(NbtOps.deniedKeyViolation("{Command:\"say hi\"}").contains("Command"));
        assertTrue(NbtOps.deniedKeyViolation("{clickEvent:{action:\"open_url\"}}").contains("clickEvent"));
        assertTrue(NbtOps.deniedKeyViolation("{pages:[\"hi\"]}").contains("pages"));
        assertTrue(NbtOps.deniedKeyViolation("{entity:{id:\"minecraft:pig\"}}") != null);
        assertTrue(NbtOps.deniedKeyViolation("{UUID:1}") != null);
    }

    @Test
    void denyFloorCoversStructureAndJigsawInEveryMode() {
        Set<String> denied = Set.of("minecraft:bedrock", "minecraft:barrier", "minecraft:command_block");
        assertTrue(NbtOps.deniedBlockEntity("minecraft:command_block", denied));
        assertTrue(NbtOps.deniedBlockEntity("minecraft:bedrock", denied));
        assertTrue(NbtOps.deniedBlockEntity("minecraft:structure_block", Set.of()));
        assertTrue(NbtOps.deniedBlockEntity("minecraft:jigsaw", Set.of()));
        assertFalse(NbtOps.deniedBlockEntity("minecraft:chest", denied));
        assertFalse(NbtOps.deniedBlockEntity("minecraft:chest", Set.of()));
    }

    @Test
    void targetShapeParsesEntityAndBlockSelectors() throws Exception {
        var mapper = ToolRouter.MAPPER;
        NbtOps.Target byUuid = NbtOps.target(mapper.createObjectNode()
            .put("target", "entity").put("uuid", "123e4567-e89b-12d3-a456-426614174000"));
        assertTrue(byUuid.entity());
        assertEquals("123e4567-e89b-12d3-a456-426614174000", byUuid.uuid().toString());

        NbtOps.Target byPos = NbtOps.target(mapper.readTree(
            "{\"target\":\"entity\",\"pos\":[1,64,-2]}"));
        assertTrue(byPos.entity());
        assertEquals(-2, byPos.z());

        NbtOps.Target block = NbtOps.target(mapper.readTree(
            "{\"target\":\"block_entity\",\"pos\":[5,70,6]}"));
        assertTrue(block.blockEntity());

        assertThrows(NbtOps.NbtError.class, () -> NbtOps.target(mapper.readTree(
            "{\"target\":\"block_entity\"}")));
        assertThrows(NbtOps.NbtError.class, () -> NbtOps.target(mapper.readTree(
            "{\"target\":\"player\",\"pos\":[0,0,0]}")));
        assertThrows(NbtOps.NbtError.class, () -> NbtOps.target(mapper.readTree(
            "{\"target\":\"entity\",\"uuid\":\"not-a-uuid\"}")));
    }

    @Test
    void auditHashIsStableAndContentFree() {
        String a = NbtOps.hash("{CustomName:\"Cow\"}");
        assertEquals(a, NbtOps.hash("{CustomName:\"Cow\"}"));
        assertTrue(a.startsWith("sha256:") && a.length() == "sha256:".length() + 16);
        assertFalse(a.contains("Cow"));
        NbtOps.Target t = new NbtOps.Target("block_entity", null, 1, 2, 3);
        String line = NbtOps.summarize(t, 20, a, true);
        assertTrue(line.contains("target=block@1,2,3"));
        assertTrue(line.contains("bytes=20"));
        assertFalse(line.contains("Cow"));
    }
}
