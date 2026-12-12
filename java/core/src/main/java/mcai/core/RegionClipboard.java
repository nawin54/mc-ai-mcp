package mcai.core;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-session region snapshot for copy_region/paste_clipboard/move_region.
 * Memory only; one clipboard per session, replaced by the next copy and
 * cleared on session_end.
 */
public final class RegionClipboard {
    /** Hard cap for one clipboard (blocks, air included). */
    public static final long MAX_VOLUME = 262_144;

    /** block=null means "adapter could not read states" (states_lost warning on paste). */
    public record Entry(int x, int y, int z, String block, Map<String, String> states) {}

    /** statesRead=false when the adapter cannot read block states (paste warns states_lost). */
    public record Snapshot(String sessionId, String moveId, int dx, int dy, int dz, boolean statesRead,
                           List<Entry> entries) {
        public long volume() {
            return (long) dx * dy * dz;
        }
    }

    private final Map<String, Snapshot> bySession = new ConcurrentHashMap<>();

    public void put(Snapshot snapshot) {
        bySession.put(snapshot.sessionId(), snapshot);
    }

    /** Current clipboard for a session, or null when none was copied. */
    public Snapshot get(String sessionId) {
        return bySession.get(sessionId);
    }

    public void clear(String sessionId) {
        bySession.remove(sessionId);
    }
}
