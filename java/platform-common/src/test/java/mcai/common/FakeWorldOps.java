package mcai.common;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** In-memory WorldOps for unit tests (no Bukkit runtime needed). */
final class FakeWorldOps implements WorldOps {
    final Map<String, String> world = new HashMap<>();
    /** Full block strings (id[prop=value,...]) written through setBlockWithStates. */
    final Map<String, String> stateFull = new HashMap<>();
    final Map<String, String> spawned = new LinkedHashMap<>();
    boolean failDisplay = false;
    boolean failSummon = false;
    private int entitySeq = 0;

    private static String key(int x, int y, int z) {
        return x + "," + y + "," + z;
    }

    @Override
    public boolean setBlock(int x, int y, int z, String blockId) {
        world.put(key(x, y, z), blockId);
        stateFull.remove(key(x, y, z));
        return true;
    }

    @Override
    public String blockStateAt(int x, int y, int z) {
        return stateFull.getOrDefault(key(x, y, z), blockAt(x, y, z));
    }

    @Override
    public int fillBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, String blockId) {
        int placed = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    world.put(key(x, y, z), blockId);
                    stateFull.remove(key(x, y, z));
                    placed++;
                }
            }
        }
        return placed;
    }

    @Override
    public String blockAt(int x, int y, int z) {
        return world.getOrDefault(key(x, y, z), "minecraft:air");
    }

    @Override
    public List<String> heightmap(int minX, int minZ, int dx, int dz, int maxY) {
        List<String> lines = new ArrayList<>();
        for (int z = 0; z < dz; z++) lines.add("0".repeat(dx));
        return lines;
    }

    @Override
    public byte[] snapshot(int minX, int minY, int minZ, int dx, int dy, int dz) {
        StringBuilder sb = new StringBuilder();
        for (int x = 0; x < dx; x++) {
            for (int y = 0; y < dy; y++) {
                for (int z = 0; z < dz; z++) {
                    sb.append(minX + x).append(',').append(minY + y).append(',').append(minZ + z)
                        .append('=').append(blockStateAt(minX + x, minY + y, minZ + z)).append('\n');
                }
            }
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public byte[] snapshotCell(int x, int y, int z) {
        return (x + "," + y + "," + z + "=" + blockStateAt(x, y, z) + "\n")
            .getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public void restore(byte[] snapshot, int minX, int minY, int minZ) {
        String text = new String(snapshot, StandardCharsets.UTF_8);
        for (String line : text.split("\n")) {
            if (line.isBlank()) continue;
            int eq = line.indexOf('=');
            String[] xyz = line.substring(0, eq).split(",");
            String key = key(Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2]));
            String value = line.substring(eq + 1);
            int br = value.indexOf('[');
            if (br > 0) {
                world.put(key, value.substring(0, br));
                stateFull.put(key, value);
            } else {
                world.put(key, value);
                stateFull.remove(key);
            }
        }
    }

    @Override
    public boolean supportsBlockStates() {
        return true;
    }

    private static String full(String blockId, Map<String, String> states) {
        if (states == null || states.isEmpty()) return blockId;
        StringBuilder sb = new StringBuilder(blockId).append('[');
        boolean first = true;
        for (Map.Entry<String, String> e : new java.util.TreeMap<>(states).entrySet()) {
            if (!first) sb.append(',');
            sb.append(e.getKey()).append('=').append(e.getValue());
            first = false;
        }
        return sb.append(']').toString();
    }

    @Override
    public BlockWrite setBlockWithStates(int x, int y, int z, String blockId, Map<String, String> states) {
        world.put(key(x, y, z), blockId);
        stateFull.put(key(x, y, z), full(blockId, states));
        return new BlockWrite(true, 0);
    }

    @Override
    public BlockWrite fillBoxWithStates(int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                        String blockId, Map<String, String> states) {
        int placed = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    world.put(key(x, y, z), blockId);
                    stateFull.put(key(x, y, z), full(blockId, states));
                    placed++;
                }
            }
        }
        return new BlockWrite(placed > 0, 0);
    }

    @Override
    public String spawnEntity(String opType, int x, int y, int z, JsonNode spec) {
        if (failDisplay && "spawn_display".equals(opType)) return null;
        if (failSummon && "summon_mob".equals(opType)) return null;
        String ref = "fake-e" + (++entitySeq);
        spawned.put(ref, opType);
        return ref;
    }

    @Override
    public boolean removeEntity(String ref) {
        return spawned.remove(ref) != null;
    }

    @Override
    public boolean supportsEntityDecor() {
        return true;
    }
}
