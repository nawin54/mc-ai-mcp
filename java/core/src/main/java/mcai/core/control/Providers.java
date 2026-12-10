package mcai.core.control;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;

/** Read-only world-awareness providers shared by embedded tools and broker replies. */
public interface Providers {
    interface Players {
        List<Map<String, Object>> players();
    }

    interface World {
        Map<String, Object> world();
    }

    /** Registry catalog backing search_registry; kind is "block" or "entity". */
    interface Registry {
        List<String> ids(String kind);
    }

    /**
     * Deep block reads backing scan_region/get_block/verify_plan. Implementations
     * must be safe to call from the MCP endpoint thread (platforms marshal to the
     * world thread where needed).
     */
    interface Deep {
        /** Palette histogram top-12, min/max top height, water/lava flags. */
        ObjectNode scan(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, boolean palette, boolean height);

        /** One block as {id, states?}; null for air. */
        ObjectNode block(int x, int y, int z);

        /** Verify [{pos:[x,y,z], block:"minecraft:x"}] cells; returns {checked, pass, mismatches, truncated, mismatched_total}. */
        ObjectNode verify(JsonNode cells);
    }

    /**
     * Box map reads backing find_blocks/get_entities/get_biome. Same threading
     * contract as {@link Deep}: implementations marshal to the world thread.
     */
    interface MapRead {
        /** Matching positions: {positions:[{pos,id}] up to 256, total, truncated}. */
        ObjectNode findBlocks(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, List<String> ids);

        /** Non-player entities in the box: {entities:[{type,uuid,pos}] up to 256, total, truncated}. */
        ObjectNode entities(int minX, int minY, int minZ, int maxX, int maxY, int maxZ);

        /** Dominant biome plus top-3 counts, sampled per column: {biome, counts, sampled}. */
        ObjectNode biome(int minX, int minY, int minZ, int maxX, int maxY, int maxZ);
    }
}
