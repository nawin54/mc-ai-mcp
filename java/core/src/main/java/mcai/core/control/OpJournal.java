package mcai.core.control;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** In-process op journal for embedded mode: per-session seq, states, cancel, pause, depth. */
public final class OpJournal {
    public record JOp(long seq, String sessionId, String type, JsonNode payload, String state, String reason) {}

    private final Map<String, List<JOp>> bySession = new LinkedHashMap<>();
    private final Map<String, Long> nextSeq = new LinkedHashMap<>();
    private final Set<String> paused = new HashSet<>();

    public synchronized void pause(String sessionId) {
        paused.add(sessionId);
    }

    public synchronized void resume(String sessionId) {
        paused.remove(sessionId);
    }

    public synchronized boolean isPaused(String sessionId) {
        return paused.contains(sessionId);
    }

    public synchronized JOp enqueue(String sessionId, String type, JsonNode payload) {
        long seq = nextSeq.merge(sessionId, 1L, Long::sum);
        JOp op = new JOp(seq, sessionId, type, payload, "queued", null);
        bySession.computeIfAbsent(sessionId, k -> new ArrayList<>()).add(op);
        return op;
    }

    public synchronized List<JOp> queued(String sessionId) {
        List<JOp> out = new ArrayList<>();
        for (JOp op : bySession.getOrDefault(sessionId, List.of())) {
            if ("queued".equals(op.state())) out.add(op);
        }
        return out;
    }

    public synchronized void ack(String sessionId, long seq, String state, String reason) {
        List<JOp> ops = bySession.get(sessionId);
        if (ops == null || seq < 1 || seq > ops.size()) throw new IllegalStateException("op not found: " + seq);
        JOp cur = ops.get((int) (seq - 1));
        ops.set((int) (seq - 1), new JOp(cur.seq(), cur.sessionId(), cur.type(), cur.payload(), state, reason));
    }

    public synchronized void cancelAll(String sessionId) {
        List<JOp> ops = bySession.get(sessionId);
        if (ops == null) return;
        for (int i = 0; i < ops.size(); i++) {
            JOp op = ops.get(i);
            if ("queued".equals(op.state())) {
                ops.set(i, new JOp(op.seq(), op.sessionId(), op.type(), op.payload(), "canceled", "canceled"));
            }
        }
    }

    public synchronized int depth(String sessionId) {
        return queued(sessionId).size();
    }

    public synchronized JOp get(String sessionId, long seq) {
        List<JOp> ops = bySession.getOrDefault(sessionId, List.of());
        if (seq < 1 || seq > ops.size()) throw new IllegalStateException("op not found: " + seq);
        return ops.get((int) (seq - 1));
    }

    public synchronized List<JOp> all(String sessionId) {
        return List.copyOf(bySession.getOrDefault(sessionId, List.of()));
    }
}
