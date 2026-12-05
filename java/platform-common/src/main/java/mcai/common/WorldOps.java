package mcai.common;

import java.util.List;

/** Minimal world access SPI so op logic is testable without a live Bukkit world. */
public interface WorldOps {
    boolean setBlock(int x, int y, int z, String blockId);

    int fillBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, String blockId);

    String blockAt(int x, int y, int z);

    List<String> heightmap(int minX, int minZ, int dx, int dz, int maxY);

    byte[] snapshot(int minX, int minY, int minZ, int dx, int dy, int dz);

    void restore(byte[] snapshot, int minX, int minY, int minZ);
}
