package mcai.common;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;

/** Minimal world access SPI so op logic is testable without a live Bukkit world. */
public interface WorldOps {
    boolean setBlock(int x, int y, int z, String blockId);

    int fillBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, String blockId);

    String blockAt(int x, int y, int z);

    /**
     * Full block string with state properties ("minecraft:oak_stairs[facing=east,half=bottom]"),
     * or null when this adapter cannot read states. Used by copy_region.
     */
    default String blockStateAt(int x, int y, int z) {
        return null;
    }

    List<String> heightmap(int minX, int minZ, int dx, int dz, int maxY);

    byte[] snapshot(int minX, int minY, int minZ, int dx, int dy, int dz);

    /**
     * One-cell undo snapshot. Adapters that can read states override this so a
     * state edit's undo restores the exact previous block string; the default
     * keeps the legacy id-only cell snapshot.
     */
    default byte[] snapshotCell(int x, int y, int z) {
        return snapshot(x, y, z, 1, 1, 1);
    }

    void restore(byte[] snapshot, int minX, int minY, int minZ);

    /** Result of a state-aware write; ignoredStates counts unknown/invalid keys. */
    record BlockWrite(boolean ok, int ignoredStates) {
        public static BlockWrite of(boolean ok) { return new BlockWrite(ok, 0); }
    }

    /** True when this adapter can apply block state overrides (heartbeat block_states). */
    default boolean supportsBlockStates() {
        return false;
    }

    /** Write one block with state overrides; adapters without support fall back to the default state. */
    default BlockWrite setBlockWithStates(int x, int y, int z, String blockId, Map<String, String> states) {
        return BlockWrite.of(setBlock(x, y, z, blockId));
    }

    /** Fill a box with state overrides; adapters without support fall back to the default state. */
    default BlockWrite fillBoxWithStates(int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                         String blockId, Map<String, String> states) {
        return BlockWrite.of(fillBox(minX, minY, minZ, maxX, maxY, maxZ, blockId) > 0);
    }

    /**
     * Spawn a decoration entity. opType is one of spawn_armor_stand, spawn_display,
     * spawn_item_frame, summon_mob; spec is the op payload. Returns an opaque entity
     * reference (UUID string) or null when the adapter cannot spawn it.
     */
    default String spawnEntity(String opType, int x, int y, int z, JsonNode spec) {
        return null;
    }

    /** Remove a previously spawned entity by the opaque reference. */
    default boolean removeEntity(String ref) {
        return false;
    }

    /** True when the adapter supports decoration entities incl. display entities. */
    default boolean supportsEntityDecor() {
        return false;
    }
}
