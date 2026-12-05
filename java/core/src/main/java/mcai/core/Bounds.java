package mcai.core;

/** Inclusive axis-aligned box: min corner (x,y,z) and size (dx,dy,dz). */
public record Bounds(int x, int y, int z, int dx, int dy, int dz) {
    public int maxX() { return x + dx - 1; }
    public int maxY() { return y + dy - 1; }
    public int maxZ() { return z + dz - 1; }

    public boolean contains(Bounds inner) {
        return inner.x >= x && inner.y >= y && inner.z >= z
            && inner.maxX() <= maxX() && inner.maxY() <= maxY() && inner.maxZ() <= maxZ();
    }

    public boolean intersects(Bounds other) {
        return x <= other.maxX() && other.x <= maxX()
            && y <= other.maxY() && other.y <= maxY()
            && z <= other.maxZ() && other.z <= maxZ();
    }

    public long volume() { return (long) dx * dy * dz; }

    /** Build from min corner and max corner (both inclusive). */
    public static Bounds ofCorners(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        return new Bounds(minX, minY, minZ, maxX - minX + 1, maxY - minY + 1, maxZ - minZ + 1);
    }
}
