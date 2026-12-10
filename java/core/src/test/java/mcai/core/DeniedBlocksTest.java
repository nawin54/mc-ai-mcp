package mcai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

class DeniedBlocksTest {
    @Test
    void parseDefaultsWhenNull() {
        assertEquals(DeniedBlocks.DEFAULT, DeniedBlocks.parse(null));
        assertEquals(3, DeniedBlocks.DEFAULT.size());
    }

    @Test
    void parseBlankDisablesTheList() {
        assertTrue(DeniedBlocks.parse("").isEmpty());
        assertTrue(DeniedBlocks.parse(" , ").isEmpty());
    }

    @Test
    void parseTrimsLowercasesAndDedupes() {
        Set<String> ids = DeniedBlocks.parse(" Minecraft:Bedrock , minecraft:bedrock,minecraft:Barrier ");
        assertEquals(Set.of("minecraft:bedrock", "minecraft:barrier"), ids);
    }

    @Test
    void csvIsSortedAndDisplayMarksDisabled() {
        assertEquals("minecraft:barrier,minecraft:bedrock",
            DeniedBlocks.csv(Set.of("minecraft:bedrock", "minecraft:barrier")));
        assertEquals("(empty - deny-list disabled)", DeniedBlocks.display(Set.of()));
    }

    @Test
    void commandListsCurrentSet() {
        DeniedBlocks.CommandResult r = DeniedBlocks.command(DeniedBlocks.DEFAULT, "list", null);
        assertFalse(r.changed());
        assertTrue(r.message().startsWith("denied-blocks = "));
        assertTrue(r.message().contains("minecraft:bedrock"));
    }

    @Test
    void commandAddsAndRemoves() {
        DeniedBlocks.CommandResult add = DeniedBlocks.command(Set.of("minecraft:bedrock"), "add", "minecraft:sponge");
        assertTrue(add.changed());
        assertTrue(add.blocks().contains("minecraft:sponge"));
        assertTrue(add.message().startsWith("added minecraft:sponge;"));

        DeniedBlocks.CommandResult dup = DeniedBlocks.command(add.blocks(), "add", "minecraft:sponge");
        assertFalse(dup.changed(), "adding an existing id must not mark a change");

        DeniedBlocks.CommandResult rm = DeniedBlocks.command(add.blocks(), "remove", "minecraft:bedrock");
        assertTrue(rm.changed());
        assertFalse(rm.blocks().contains("minecraft:bedrock"));

        DeniedBlocks.CommandResult missing = DeniedBlocks.command(rm.blocks(), "remove", "minecraft:dirt");
        assertFalse(missing.changed());
        assertTrue(missing.message().contains("not on the denied-blocks list"));
    }

    @Test
    void commandRejectsInvalidIdsAndFallsBackToUsage() {
        assertThrows(IllegalArgumentException.class, () -> DeniedBlocks.command(Set.of(), "add", "lava"));
        assertThrows(IllegalArgumentException.class, () -> DeniedBlocks.command(Set.of(), "add", "Minecraft:Bedrock"));
        assertTrue(DeniedBlocks.command(Set.of(), "bogus", null).message().startsWith("usage:"));
    }
}
