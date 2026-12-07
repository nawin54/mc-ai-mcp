package mcai.fabric26;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import mcai.common.WorldOps;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Data-plane block writer for Fabric 26.x (Mojang mappings). Must be called from the server thread;
 * physics updates are off (flag 2) for TPS safety.
 */
public final class Fabric26WorldOps implements WorldOps {
    private final ServerLevel level;

    public Fabric26WorldOps(ServerLevel level) {
        this.level = level;
    }

    public boolean setBlock(int x, int y, int z, String blockId) {
        BlockState state = state(blockId);
        if (state == null) return false;
        level.setBlock(new BlockPos(x, y, z), state, 2);
        return true;
    }

    public int fillBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, String blockId) {
        BlockState state = state(blockId);
        if (state == null) return 0;
        int placed = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    level.setBlock(new BlockPos(x, y, z), state, 2);
                    placed++;
                }
            }
        }
        return placed;
    }

    public String blockAt(int x, int y, int z) {
        return BuiltInRegistries.BLOCK.getKey(level.getBlockState(new BlockPos(x, y, z)).getBlock()).toString();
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
                    if (!level.getBlockState(new BlockPos(minX + x, y, minZ + z)).isAir()) {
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
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    public void restore(byte[] snapshot, int minX, int minY, int minZ) {
        String text = new String(snapshot, StandardCharsets.UTF_8);
        for (String line : text.split("\n")) {
            if (line.isBlank()) continue;
            int eq = line.indexOf('=');
            if (eq < 0) continue;
            String[] xyz = line.substring(0, eq).split(",");
            if (xyz.length != 3) continue;
            setBlock(Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2]),
                line.substring(eq + 1));
        }
    }

    private static BlockState state(String blockId) {
        Identifier id;
        try {
            id = Identifier.parse(blockId);
        } catch (RuntimeException e) {
            return null;
        }
        Block block = BuiltInRegistries.BLOCK.get(id).map(h -> h.value()).orElse(null);
        if (block == null) return null;
        if (block == Blocks.AIR && !id.equals(BuiltInRegistries.BLOCK.getKey(Blocks.AIR))) return null;
        return block.defaultBlockState();
    }
}
