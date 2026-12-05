package mcai.common;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** In-memory WorldOps for unit tests (no Bukkit runtime needed). */
final class FakeWorldOps implements WorldOps {
    final Map<String, String> world = new HashMap<>();

    private static String key(int x, int y, int z) {
        return x + "," + y + "," + z;
    }

    @Override
    public boolean setBlock(int x, int y, int z, String blockId) {
        world.put(key(x, y, z), blockId);
        return true;
    }

    @Override
    public int fillBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, String blockId) {
        int placed = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    world.put(key(x, y, z), blockId);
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
                        .append('=').append(blockAt(minX + x, minY + y, minZ + z)).append('\n');
                }
            }
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public void restore(byte[] snapshot, int minX, int minY, int minZ) {
        String text = new String(snapshot, StandardCharsets.UTF_8);
        for (String line : text.split("\n")) {
            if (line.isBlank()) continue;
            int eq = line.indexOf('=');
            String[] xyz = line.substring(0, eq).split(",");
            world.put(key(Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2])),
                line.substring(eq + 1));
        }
    }
}
