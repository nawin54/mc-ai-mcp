package mcai.paper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Catalog filtering and the no-server dimension fallback (Material needs a live registry). */
class PaperRegistryTest {
    private static final List<PaperRegistry.Row> ROWS = List.of(
        new PaperRegistry.Row("STONE", true, true),
        new PaperRegistry.Row("STICK", false, true),
        new PaperRegistry.Row("OAK_STAIRS", true, true),
        new PaperRegistry.Row("LEGACY_STONE", false, false),
        new PaperRegistry.Row("WATER", false, false));

    @Test
    void itemCatalogKeepsItemRowsAndSkipsLegacy() {
        List<String> items = PaperRegistry.catalog(ROWS, true);
        assertEquals(List.of("minecraft:stone", "minecraft:stick", "minecraft:oak_stairs"), items);
    }

    @Test
    void blockCatalogKeepsBlockRowsOnly() {
        List<String> blocks = PaperRegistry.catalog(ROWS, false);
        assertEquals(List.of("minecraft:stone", "minecraft:oak_stairs"), blocks);
        assertFalse(blocks.contains("minecraft:stick"), "stick is not a block");
    }

    @Test
    void dimensionCatalogFallsBackToVanillaWithoutAServer() {
        assertEquals(List.of("minecraft:overworld", "minecraft:the_end", "minecraft:the_nether"),
            PaperRegistry.ids("dimension"));
    }
}
