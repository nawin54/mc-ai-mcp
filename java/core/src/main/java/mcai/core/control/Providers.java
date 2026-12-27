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

    /** Registry catalog backing search_registry; kind is block|entity|item|dimension. */
    interface Registry {
        List<String> ids(String kind);
    }

    /** Recent failed ops per session (bounded ring kept by the adapter executor; newest last). */
    interface Errors {
        List<RecentError> recent(String sessionId);
    }

    /** One failed op for get_status; no payload/args data survives into the reply. */
    record RecentError(long seq, String op, String code, String message) {}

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
     * Block-state registry readback backing edit_block_states/list_block_states.
     * Same threading contract as {@link Deep}: implementations marshal to the
     * world thread and soft-fail (null) when their registry cannot answer.
     */
    interface BlockStates {
        /** Current {id, states?} at pos; null for air/unreadable. */
        ObjectNode read(int x, int y, int z);

        /** Valid {block, properties:[{name, values}]} or null when unavailable. */
        ObjectNode describe(String blockId);
    }

    /**
     * Light scan backing scan_light (v0.18.0). Implementations marshal to the
     * world thread and return {cells,threshold,effective,block,sky,dark,dark_total,truncated}.
     * Java adapters compute block+sky; Bedrock may return total-only effective with null channels.
     */
    interface Light {
        ObjectNode scan(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, int threshold);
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

    /**
     * Entity cleanup backing clear_entities (v0.17.0). Removes non-player entities
     * inside the box whose type is in types; named entities are preserved unless
     * includeNamed. Returns {removed, by_type, truncated} or null when unsupported.
     */
    interface EntityClear {
        ObjectNode clear(int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                         List<String> types, boolean includeNamed, int limit);
    }

    /**
     * In-game approval prompt for askeverytime plans. Implementations message
     * the requester (clickable buttons where supported) and return false when
     * the player is offline or the platform has no chat prompt.
     */
    interface PlanPrompt {
        boolean prompt(String player, String planId, String summary, int batches, int actions, long ttlSeconds);
    }

    /**
     * NBT read/write backing get_nbt/set_nbt (v0.15.0). Implementations marshal
     * to the world thread, enforce the block-entity deny-list via
     * {@link NbtOps#deniedBlockEntity} and throw {@link NbtOps.NbtError}
     * (denied_nbt, nbt_unsupported, unknown_entity, not_block_entity, ...).
     * Entity targets must be inside the session extent or spawned by the session.
     */
    interface Nbt {
        /** Serialized SNBT (or a bounded projection) for one target. */
        ObjectNode read(NbtOps.Target target, String path, SessionRegistry.Session session);

        /** Merge (default) or replace (fullaccess only) writes of a validated SNBT payload. */
        ObjectNode write(NbtOps.Target target, String snbt, boolean merge, SessionRegistry.Session session);
    }

    /**
     * Opt-in live actions backing teleport_player/give_item/send_message/
     * set_time/set_weather/play_sound. Implementations marshal to the world
     * thread and throw {@link ActionError} for user-visible failures
     * (unknown_player, invalid_item, invalid_sound, inventory_full).
     */
    interface Actions {
        /** Teleport an online player by exact name to block coordinates. */
        void teleport(String player, double x, double y, double z);

        /** Give count (1..64) of a namespaced item id; returns the count actually given. */
        int give(String player, String item, int count);

        /** Private chat message to one online player (never broadcast). */
        void message(String player, String message);

        /** Set the world time in ticks (0..24000). */
        void time(long ticks);

        /** Set weather clear|rain|thunder; durationSeconds null = adapter default. */
        void weather(String weather, Integer durationSeconds);

        /** Play a namespaced sound id for a player (pos null) or at block coords. */
        void sound(String sound, String player, double[] pos);
    }
}
