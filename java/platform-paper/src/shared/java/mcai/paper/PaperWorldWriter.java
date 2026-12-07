package mcai.paper;

import java.util.ArrayList;
import java.util.List;
import mcai.common.WorldOps;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;

/** Data-plane block writer. Physics updates are off by default for TPS safety. */
public final class PaperWorldWriter implements WorldOps {
    private final World world;

    public PaperWorldWriter(World world) {
        this.world = world;
    }

    public World world() {
        return world;
    }

    public boolean setBlock(int x, int y, int z, String blockId) {
        Material material = Material.matchMaterial(blockId);
        if (material == null || !material.isBlock()) return false;
        world.getBlockAt(x, y, z).setBlockData(material.createBlockData(), false);
        return true;
    }

    public int fillBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, String blockId) {
        Material material = Material.matchMaterial(blockId);
        if (material == null || !material.isBlock()) return 0;
        BlockData data = material.createBlockData();
        int placed = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    world.getBlockAt(x, y, z).setBlockData(data, false);
                    placed++;
                }
            }
        }
        return placed;
    }

    public String blockAt(int x, int y, int z) {
        return world.getBlockAt(x, y, z).getType().getKey().toString();
    }

    /** Base36 height grid (top non-air block), row-major over (dz, dx). */
    private static String height36(int y) {
        String s = Integer.toString(Math.max(0, y), 36);
        return s.length() == 1 ? "0" + s : s;
    }

    public List<String> heightmap(int minX, int minZ, int dx, int dz, int maxY) {
        List<String> lines = new ArrayList<>(dz);
        for (int z = 0; z < dz; z++) {
            StringBuilder line = new StringBuilder(dx);
            for (int x = 0; x < dx; x++) {
                int height = 0;
                for (int y = maxY; y >= -64; y--) {
                    if (world.getBlockAt(minX + x, y, minZ + z).getType() != Material.AIR) {
                        height = y;
                        break;
                    }
                }
                line.append(height36(height));
            }
            lines.add(line.toString());
        }
        return lines;
    }

    public byte[] snapshot(int minX, int minY, int minZ, int dx, int dy, int dz) {
        StringBuilder sb = new StringBuilder();
        for (int x = 0; x < dx; x++) {
            for (int y = 0; y < dy; y++) {
                for (int z = 0; z < dz; z++) {
                    String id = blockAt(minX + x, minY + y, minZ + z);
                    sb.append(minX + x).append(',').append(minY + y).append(',').append(minZ + z)
                        .append('=').append(id).append('\n');
                }
            }
        }
        return sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    public void restore(byte[] snapshot, int minX, int minY, int minZ) {
        String text = new String(snapshot, java.nio.charset.StandardCharsets.UTF_8);
        for (String line : text.split("\n")) {
            if (line.isBlank()) continue;
            int eq = line.indexOf('=');
            if (eq < 0) continue;
            String[] xyz = line.substring(0, eq).split(",");
            if (xyz.length != 3) continue;
            setBlock(Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2]), line.substring(eq + 1));
        }
    }
}
