package mcai.common;

import java.util.ArrayDeque;
import java.util.Optional;

/** Bounded ring of pre-write region snapshots for /aibuild undo (default capacity 8). */
public final class SnapshotRing {
    public record Snap(long seq, String region, int minX, int minY, int minZ, byte[] data) {}

    private final int capacity;
    private final ArrayDeque<Snap> ring = new ArrayDeque<>();

    public SnapshotRing(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("capacity must be >= 1");
        this.capacity = capacity;
    }

    public synchronized void push(Snap snap) {
        ring.addLast(snap);
        while (ring.size() > capacity) ring.removeFirst();
    }

    public synchronized Optional<Snap> latest() {
        return Optional.ofNullable(ring.peekLast());
    }

    public synchronized Optional<Snap> pop() {
        return Optional.ofNullable(ring.pollLast());
    }

    public synchronized Optional<Snap> get(long seq) {
        for (Snap s : ring) {
            if (s.seq() == seq) return Optional.of(s);
        }
        return Optional.empty();
    }

    public synchronized int size() {
        return ring.size();
    }
}
