package mcai.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import mcai.core.Bounds;
import mcai.core.RegionClipboard;
import mcai.core.control.Providers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OpExecutorTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private OpExecutor executor(FakeWorldOps world, Path dir) {
        return new OpExecutor(world, new SnapshotRing(8), new TemplateStore(dir));
    }

    private static JsonNode op(String type, String payloadJson) throws Exception {
        return opSeq(1, type, payloadJson);
    }

    private static JsonNode opSeq(long seq, String type, String payloadJson) throws Exception {
        return MAPPER.readTree("{\"seq\":" + seq + ",\"type\":\"" + type + "\",\"payload\":" + payloadJson + "}");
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
    void setBlockWithStatesKeepsTheExactPreviousStateForUndo(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        world.setBlockWithStates(2, 0, 2, "minecraft:oak_stairs",
            Map.of("facing", "east", "half", "top", "shape", "straight", "waterlogged", "false"));
        assertTrue(ex.apply(op("set_block",
            "{\"pos\":[2,0,2],\"block\":\"minecraft:oak_stairs\","
                + "\"states\":{\"facing\":\"south\",\"half\":\"top\",\"shape\":\"straight\",\"waterlogged\":\"false\"}}")).ok());
        assertEquals("minecraft:oak_stairs[facing=south,half=top,shape=straight,waterlogged=false]",
            world.blockStateAt(2, 0, 2));
        assertTrue(ex.apply(op("undo_last", "{}")).ok(), "the state edit is one undoable op");
        assertEquals("minecraft:oak_stairs[facing=east,half=top,shape=straight,waterlogged=false]",
            world.blockStateAt(2, 0, 2), "undo restores the exact previous block string");
        assertFalse(ex.apply(op("undo_last", "{}")).ok(), "only one snapshot was pushed");
    }

    @Test
    void fillBoxWithHolesSkipsHolesAndUndoRestores(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        assertTrue(ex.apply(op("fill_box",
            "{\"box\":{\"min\":[0,0,0],\"max\":[3,1,0]},\"block\":\"minecraft:stone\","
                + "\"holes\":[{\"min\":[1,0,0],\"max\":[2,1,0]}]}")).ok());
        assertEquals("minecraft:air", world.blockAt(1, 0, 0), "hole must stay untouched");
        assertEquals("minecraft:air", world.blockAt(2, 1, 0));
        assertEquals("minecraft:stone", world.blockAt(0, 0, 0), "blocks outside the hole are filled");
        assertEquals("minecraft:stone", world.blockAt(3, 1, 0));
        assertTrue(ex.apply(op("undo_last", "{}")).ok());
        assertEquals("minecraft:air", world.blockAt(0, 0, 0), "undo restores the full fill box");
    }

    @Test
    void fillBoxBoundaryAndOverlappingHolesAreAllowed(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        assertTrue(ex.apply(op("fill_box",
            "{\"box\":{\"min\":[0,0,0],\"max\":[2,0,2]},\"block\":\"minecraft:stone\","
                + "\"holes\":[{\"min\":[0,0,0],\"max\":[0,0,0]},"
                + "{\"min\":[1,0,1],\"max\":[2,0,2]},{\"min\":[2,0,1],\"max\":[2,0,2]}]}")).ok());
        assertEquals("minecraft:air", world.blockAt(0, 0, 0), "corner hole");
        assertEquals("minecraft:air", world.blockAt(2, 0, 2), "overlapping holes union");
        assertEquals("minecraft:stone", world.blockAt(1, 0, 0));
    }

    @Test
    void fillBoxCoveredEntirelyByHolesIsRejected(@TempDir Path dir) throws Exception {
        OpExecutor ex = executor(new FakeWorldOps(), dir);
        OpExecutor.Outcome out = ex.apply(op("fill_box",
            "{\"box\":{\"min\":[0,0,0],\"max\":[1,0,1]},\"block\":\"minecraft:stone\","
                + "\"holes\":[{\"min\":[0,0,0],\"max\":[1,0,1]}]}"));
        assertFalse(out.ok());
        assertEquals("empty_fill", out.reason());
        assertFalse(ex.apply(op("undo_last", "{}")).ok(), "rejected fill must not push a snapshot");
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

    @Test
    void spawnEntitiesTrackedUndoKillsAndLimitEnforced(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = new OpExecutor(world, new SnapshotRing(8), new TemplateStore(dir), 2);
        String pos = "\"session_id\":\"s1\",\"pos\":[0,64,0]";
        assertTrue(ex.apply(op("spawn_armor_stand", "{" + pos + ",\"pose\":\"salute\"}")).ok());
        assertTrue(ex.apply(op("spawn_item_frame", "{" + pos + ",\"facing\":\"north\"}")).ok());
        OpExecutor.Outcome over = ex.apply(op("summon_mob", "{" + pos + ",\"type\":\"minecraft:pig\"}"));
        assertFalse(over.ok());
        assertEquals("entity_limit", over.reason());
        assertEquals(2, ex.entityCount("s1"));
        assertTrue(ex.apply(op("undo_last", "{}")).ok());
        assertEquals(1, world.spawned.size(), "undo_last kills the newest spawned entity");
        assertEquals(1, ex.entityCount("s1"));
    }

    @Test
    void sessionEndKeepFalseDespawnsTrackedEntities(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        String pos = "\"session_id\":\"s1\",\"pos\":[0,64,0]";
        assertTrue(ex.apply(op("spawn_armor_stand", "{" + pos + "}")).ok());
        assertTrue(ex.apply(op("spawn_item_frame", "{" + pos + "}")).ok());
        assertTrue(ex.apply(op("session_end", "{\"session_id\":\"s1\",\"keep_blocks\":false}")).ok());
        assertEquals(0, world.spawned.size(), "keep_blocks=false despawns every tracked entity");
        assertEquals(0, ex.entityCount("s1"));
    }

    @Test
    void sessionEndKeepTrueKeepsEntities(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        String pos = "\"session_id\":\"s1\",\"pos\":[0,64,0]";
        assertTrue(ex.apply(op("spawn_armor_stand", "{" + pos + "}")).ok());
        assertTrue(ex.apply(op("session_end", "{\"session_id\":\"s1\",\"keep_blocks\":true}")).ok());
        assertEquals(1, world.spawned.size(), "keep_blocks=true leaves entities in the world");
        assertEquals(0, ex.entityCount("s1"), "registry is cleared on session end");
    }

    @Test
    void spawnDisplayUnsupportedMapsReason(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        world.failDisplay = true;
        OpExecutor ex = executor(world, dir);
        OpExecutor.Outcome out = ex.apply(op("spawn_display",
            "{\"session_id\":\"s1\",\"kind\":\"text\",\"text\":\"hi\",\"pos\":[0,64,0]}"));
        assertFalse(out.ok());
        assertEquals("display_unsupported", out.reason());
    }

    @Test
    void summonMobFailureNamesTheEntityTypeAndRecordsLastError(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        world.failSummon = true;
        OpExecutor ex = executor(world, dir);
        OpExecutor.Outcome out = ex.apply(op("summon_mob",
            "{\"session_id\":\"s1\",\"pos\":[0,64,0],\"type\":\"minecraft:cow\"}"));
        assertFalse(out.ok());
        assertEquals("entity_decor_unsupported: minecraft:cow", out.reason());
        List<Providers.RecentError> errors = ex.recentErrors("s1");
        assertEquals(1, errors.size());
        Providers.RecentError e = errors.get(0);
        assertEquals(1L, e.seq());
        assertEquals("summon_mob", e.op());
        assertEquals("entity_decor_unsupported", e.code());
        assertEquals("entity_decor_unsupported: minecraft:cow", e.message());
        assertTrue(ex.recentErrors("other").isEmpty(), "errors are per session");
    }

    @Test
    void summonMobSuccessReturnsTrackedRefAndRecordsNoError(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        assertTrue(ex.apply(op("summon_mob",
            "{\"session_id\":\"s1\",\"pos\":[0,64,0],\"type\":\"minecraft:cow\",\"name\":\"Bessie\"}")).ok());
        assertEquals(1, ex.entityCount("s1"));
        assertEquals("summon_mob", world.spawned.get("fake-e1"));
        assertTrue(ex.recentErrors("s1").isEmpty(), "applied ops never populate the error ring");
    }

    @Test
    void recentErrorsRingKeepsNewestThreeAndSessionEndClears(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        world.failSummon = true;
        OpExecutor ex = executor(world, dir);
        for (int seq = 1; seq <= 5; seq++) {
            ex.apply(opSeq(seq, "summon_mob",
                "{\"session_id\":\"s1\",\"pos\":[0,64,0],\"type\":\"minecraft:cow\"}"));
        }
        List<Providers.RecentError> errors = ex.recentErrors("s1");
        assertEquals(OpExecutor.RECENT_ERROR_MAX, errors.size());
        assertEquals(List.of(3L, 4L, 5L), errors.stream().map(Providers.RecentError::seq).toList(),
            "newest last, older entries dropped");
        assertTrue(ex.apply(op("session_end", "{\"session_id\":\"s1\",\"keep_blocks\":true}")).ok());
        assertTrue(ex.recentErrors("s1").isEmpty(), "session_end clears the ring");
    }

    @Test
    void deniedBlocksRejectEveryWorldOpAtApply(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir); // default list: bedrock/barrier/command_block
        assertEquals("denied_block:minecraft:command_block", ex.apply(op("set_block",
            "{\"pos\":[0,0,0],\"block\":\"minecraft:command_block\"}")).reason());
        assertEquals("denied_block:minecraft:barrier", ex.apply(op("fill_box",
            "{\"box\":{\"min\":[0,0,0],\"max\":[1,0,1]},\"block\":\"minecraft:barrier\"}")).reason());
        assertEquals("denied_block:minecraft:bedrock", ex.apply(op("replace_blocks",
            "{\"box\":{\"min\":[0,0,0],\"max\":[1,0,0]},"
                + "\"from\":\"minecraft:stone\",\"to\":\"minecraft:bedrock\"}")).reason());
        assertEquals("minecraft:air", world.blockAt(0, 0, 0), "rejected ops must not write");
        assertFalse(ex.apply(op("undo_last", "{}")).ok(), "rejected ops must not push snapshots");
    }

    @Test
    void pasteTemplateWithDeniedBlockIsRejectedBeforeWriting(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        world.setBlock(0, 0, 0, "minecraft:command_block");
        assertTrue(ex.apply(op("save_template",
            "{\"name\":\"bad\",\"region\":{\"min\":[0,0,0],\"max\":[0,0,0]}}")).ok());
        OpExecutor.Outcome out = ex.apply(op("paste_template",
            "{\"template\":\"bad\",\"anchor\":[9,0,9]}"));
        assertFalse(out.ok());
        assertEquals("denied_block:minecraft:command_block", out.reason());
        assertEquals("minecraft:air", world.blockAt(9, 0, 9));
    }

    @Test
    void customDenyListCanOpenDefaultsAndCloseOthers(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        ex.setDeniedBlocks(Set.of("minecraft:sponge"));
        assertTrue(ex.apply(op("set_block",
            "{\"pos\":[0,0,0],\"block\":\"minecraft:command_block\"}")).ok(),
            "custom list replaces the defaults");
        OpExecutor.Outcome sponge = ex.apply(op("set_block",
            "{\"pos\":[1,0,0],\"block\":\"minecraft:sponge\"}"));
        assertFalse(sponge.ok());
        assertEquals("denied_block:minecraft:sponge", sponge.reason());
    }

    @Test
    void copyAndPasteRotatesStatesAndUndoRestores(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        world.setBlockWithStates(0, 0, 0, "minecraft:oak_stairs",
            Map.of("facing", "east", "half", "bottom", "shape", "straight", "waterlogged", "false"));
        assertTrue(ex.apply(op("copy_region",
            "{\"session_id\":\"s1\",\"box\":{\"min\":[0,0,0],\"max\":[0,0,0]}}")).ok());
        Bounds extent = new Bounds(0, 0, 0, 16, 8, 16);
        assertTrue(ex.apply(opSeq(2, "paste_clipboard",
            "{\"session_id\":\"s1\",\"anchor\":[5,0,5],\"rotation\":90}"), extent).ok());
        assertEquals("minecraft:oak_stairs", world.blockAt(5, 0, 5));
        assertTrue(world.blockStateAt(5, 0, 5).contains("facing=south"), "east rotated 90 CW is south");
        assertTrue(world.blockStateAt(5, 0, 5).contains("waterlogged=false"), "identity state kept");
        assertTrue(ex.apply(op("undo_last", "{}")).ok(), "paste pushes one undo snapshot");
        assertEquals("minecraft:air", world.blockAt(5, 0, 5));
    }

    @Test
    void pasteWithDeniedBlockIsRejectedWithEntryIndex(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        world.setBlock(0, 0, 0, "minecraft:command_block");
        world.setBlock(1, 0, 0, "minecraft:stone");
        assertTrue(ex.apply(op("copy_region",
            "{\"session_id\":\"s1\",\"box\":{\"min\":[0,0,0],\"max\":[1,0,0]}}")).ok());
        OpExecutor.Outcome out = ex.apply(opSeq(2, "paste_clipboard",
            "{\"session_id\":\"s1\",\"anchor\":[5,0,5]}"));
        assertFalse(out.ok());
        assertEquals("denied_block:minecraft:command_block:0", out.reason());
        assertEquals("minecraft:air", world.blockAt(5, 0, 5), "rejected paste writes nothing");
        assertEquals("minecraft:air", world.blockAt(6, 0, 5));
        assertFalse(ex.apply(op("undo_last", "{}")).ok(), "rejected paste pushes no snapshot");
    }

    @Test
    void pasteWithUnsupportedStateTransformIsRejected(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        world.setBlockWithStates(0, 0, 0, "minecraft:mystery_block", Map.of("weird", "1"));
        assertTrue(ex.apply(op("copy_region",
            "{\"session_id\":\"s1\",\"box\":{\"min\":[0,0,0],\"max\":[0,0,0]}}")).ok());
        OpExecutor.Outcome none = ex.apply(opSeq(2, "paste_clipboard",
            "{\"session_id\":\"s1\",\"anchor\":[5,0,5]}"));
        assertTrue(none.ok(), "untouched states paste verbatim");
        assertEquals("minecraft:mystery_block", world.blockAt(5, 0, 5));
        OpExecutor.Outcome rotated = ex.apply(opSeq(3, "paste_clipboard",
            "{\"session_id\":\"s1\",\"anchor\":[9,0,9],\"rotation\":90}"));
        assertFalse(rotated.ok());
        assertEquals("state_unsupported:minecraft:mystery_block:weird:0", rotated.reason());
        assertEquals("minecraft:air", world.blockAt(9, 0, 9));
    }

    @Test
    void copyRegionOverVolumeCapIsRejected(@TempDir Path dir) throws Exception {
        OpExecutor ex = executor(new FakeWorldOps(), dir);
        OpExecutor.Outcome out = ex.apply(op("copy_region",
            "{\"session_id\":\"s1\",\"box\":{\"min\":[0,0,0],\"max\":[63,63,64]}}"));
        assertFalse(out.ok());
        assertEquals("op_too_large", out.reason());
        assertEquals(RegionClipboard.MAX_VOLUME, 262_144L);
    }

    @Test
    void pasteOutsideSessionExtentIsRejected(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        world.setBlock(0, 0, 0, "minecraft:stone");
        world.setBlock(1, 0, 0, "minecraft:stone");
        assertTrue(ex.apply(op("copy_region",
            "{\"session_id\":\"s1\",\"box\":{\"min\":[0,0,0],\"max\":[1,0,0]}}")).ok());
        Bounds extent = new Bounds(0, 0, 0, 16, 8, 16);
        OpExecutor.Outcome out = ex.apply(opSeq(2, "paste_clipboard",
            "{\"session_id\":\"s1\",\"anchor\":[15,0,15]}"), extent);
        assertFalse(out.ok());
        assertEquals("out_of_extent", out.reason());
        assertEquals("minecraft:air", world.blockAt(15, 0, 15));
    }

    @Test
    void replaceAirOnlySkipsOccupiedCells(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        world.setBlock(0, 0, 0, "minecraft:grass_block");
        world.setBlock(5, 0, 5, "minecraft:stone");
        assertTrue(ex.apply(op("copy_region",
            "{\"session_id\":\"s1\",\"box\":{\"min\":[0,0,0],\"max\":[0,0,0]}}")).ok());
        OpExecutor.Outcome skipped = ex.apply(opSeq(2, "paste_clipboard",
            "{\"session_id\":\"s1\",\"anchor\":[5,0,5],\"replace_air_only\":true}"));
        assertFalse(skipped.ok());
        assertEquals("empty_paste", skipped.reason(), "occupied cell skipped -> nothing written");
        assertEquals("minecraft:stone", world.blockAt(5, 0, 5));
        assertTrue(ex.apply(opSeq(3, "paste_clipboard",
            "{\"session_id\":\"s1\",\"anchor\":[5,0,5]}")).ok());
        assertEquals("minecraft:grass_block", world.blockAt(5, 0, 5));
    }

    @Test
    void moveRegionCopiesThenClearsAndUndoRestoresBoth(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        world.setBlockWithStates(0, 0, 0, "minecraft:oak_log", Map.of("axis", "x"));
        String box = "{\"min\":[0,0,0],\"max\":[0,0,0]}";
        assertTrue(ex.apply(opSeq(1, "copy_region",
            "{\"session_id\":\"s1\",\"box\":" + box + ",\"move_id\":\"m1\"}")).ok());
        assertTrue(ex.apply(opSeq(2, "paste_clipboard",
            "{\"session_id\":\"s1\",\"anchor\":[5,0,5],\"rotation\":90,\"mirror\":\"none\",\"move_id\":\"m1\"}")).ok());
        assertEquals("minecraft:oak_log", world.blockAt(5, 0, 5));
        assertEquals("minecraft:oak_log", world.blockAt(0, 0, 0), "source stays until the guarded clear");
        assertTrue(ex.apply(opSeq(3, "move_clear",
            "{\"session_id\":\"s1\",\"region\":" + box + ",\"move_id\":\"m1\"}")).ok());
        assertEquals("minecraft:air", world.blockAt(0, 0, 0));
        assertEquals("minecraft:oak_log", world.blockAt(5, 0, 5));
        assertTrue(ex.apply(op("undo_last", "{}")).ok(), "undo reverts the clear first");
        assertEquals("minecraft:oak_log", world.blockAt(0, 0, 0));
        assertTrue(world.blockStateAt(0, 0, 0).contains("axis=x"), "undo restores the source block state");
        assertTrue(ex.apply(op("undo_last", "{}")).ok(), "second undo reverts the paste");
        assertEquals("minecraft:air", world.blockAt(5, 0, 5));
    }

    @Test
    void moveClearRefusesWhenPasteWasRejected(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        world.setBlock(0, 0, 0, "minecraft:command_block");
        String box = "{\"min\":[0,0,0],\"max\":[0,0,0]}";
        assertTrue(ex.apply(opSeq(1, "copy_region",
            "{\"session_id\":\"s1\",\"box\":" + box + ",\"move_id\":\"m2\"}")).ok());
        assertFalse(ex.apply(opSeq(2, "paste_clipboard",
            "{\"session_id\":\"s1\",\"anchor\":[5,0,5],\"move_id\":\"m2\"}")).ok());
        OpExecutor.Outcome clear = ex.apply(opSeq(3, "move_clear",
            "{\"session_id\":\"s1\",\"region\":" + box + ",\"move_id\":\"m2\"}"));
        assertFalse(clear.ok());
        assertEquals("move_aborted", clear.reason());
        assertEquals("minecraft:command_block", world.blockAt(0, 0, 0), "source never cleared");
        assertFalse(ex.apply(op("undo_last", "{}")).ok(), "aborted move pushes no snapshots");
    }

    @Test
    void clipboardIsEmptyUntilCopyAndClearedOnSessionEnd(@TempDir Path dir) throws Exception {
        FakeWorldOps world = new FakeWorldOps();
        OpExecutor ex = executor(world, dir);
        OpExecutor.Outcome empty = ex.apply(opSeq(2, "paste_clipboard",
            "{\"session_id\":\"s1\",\"anchor\":[5,0,5]}"));
        assertFalse(empty.ok());
        assertEquals("clipboard_empty", empty.reason());
        assertTrue(ex.apply(op("copy_region",
            "{\"session_id\":\"s1\",\"box\":{\"min\":[0,0,0],\"max\":[0,0,0]}}")).ok());
        assertTrue(ex.apply(op("session_end", "{\"session_id\":\"s1\",\"keep_blocks\":true}")).ok());
        OpExecutor.Outcome after = ex.apply(opSeq(3, "paste_clipboard",
            "{\"session_id\":\"s1\",\"anchor\":[5,0,5]}"));
        assertFalse(after.ok());
        assertEquals("clipboard_empty", after.reason());
    }
}
