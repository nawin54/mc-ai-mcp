package mcai.core.control;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import mcai.core.Bounds;
import mcai.core.Rotation;

/** Java parity of the TS SessionManager (extent caps, overlap on same adapter, lock TTL). */
public final class SessionRegistry {
    public record Session(String id, String name, String adapterId, int x, int y, int z, Rotation rotation,
                          int dx, int dy, int dz, boolean fineEdit, String state, long createdAt, long lockExpiresAt) {
        public Bounds extent() {
            return new Bounds(x, y, z, dx, dy, dz);
        }
    }

    public record StartInput(String name, String adapterId, int x, int y, int z, Rotation rotation,
                             int dx, int dy, int dz, boolean fineEdit, long now) {}

    private final Map<String, Session> sessions = new HashMap<>();
    private final int maxDx;
    private final int maxDy;
    private final int maxDz;
    private final long lockTtlMs;

    public SessionRegistry(int maxDx, int maxDy, int maxDz, long lockTtlMs) {
        this.maxDx = maxDx;
        this.maxDy = maxDy;
        this.maxDz = maxDz;
        this.lockTtlMs = lockTtlMs;
    }

    public synchronized Session start(StartInput in) {
        if (in.dx() <= 0 || in.dy() <= 0 || in.dz() <= 0) throw new IllegalArgumentException("extent must be positive");
        if (in.dx() > maxDx || in.dy() > maxDy || in.dz() > maxDz) throw new IllegalStateException("extent exceeds max extent");
        Bounds box = new Bounds(in.x(), in.y(), in.z(), in.dx(), in.dy(), in.dz());
        for (Session s : sessions.values()) {
            if ("active".equals(s.state()) && s.adapterId().equals(in.adapterId()) && s.extent().intersects(box)) {
                throw new IllegalStateException("extent overlap with active session " + s.name());
            }
        }
        Session s = new Session(UUID.randomUUID().toString(), in.name(), in.adapterId(), in.x(), in.y(), in.z(),
            in.rotation(), in.dx(), in.dy(), in.dz(), in.fineEdit(), "active", in.now(), in.now() + lockTtlMs);
        sessions.put(s.id(), s);
        return s;
    }

    public synchronized Session get(String id) {
        Session s = sessions.get(id);
        if (s == null) throw new IllegalStateException("session not found");
        return s;
    }

    public synchronized List<Session> list() {
        List<Session> active = new ArrayList<>();
        for (Session s : sessions.values()) {
            if ("active".equals(s.state())) active.add(s);
        }
        return active;
    }

    public synchronized String end(String id) {
        Session s = get(id);
        sessions.put(id, new Session(s.id(), s.name(), s.adapterId(), s.x(), s.y(), s.z(), s.rotation(),
            s.dx(), s.dy(), s.dz(), s.fineEdit(), "ended", s.createdAt(), s.lockExpiresAt()));
        return id;
    }

    public synchronized void expireStale(long now) {
        for (Session s : new ArrayList<>(sessions.values())) {
            if ("active".equals(s.state()) && now > s.lockExpiresAt()) {
                sessions.put(s.id(), new Session(s.id(), s.name(), s.adapterId(), s.x(), s.y(), s.z(), s.rotation(),
                    s.dx(), s.dy(), s.dz(), s.fineEdit(), "ended", s.createdAt(), s.lockExpiresAt()));
            }
        }
    }

    public boolean contains(Session session, Bounds bounds) {
        return session.extent().contains(bounds);
    }
}
