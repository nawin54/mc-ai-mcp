package mcai.common;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * FIFO pump for broker frames (WS dispatch batches). Adapters push incoming
 * frames from the network thread; the server tick pumps them with the same
 * BudgetMath caps and reschedules while frames remain.
 *
 * Paused sessions keep their frames parked (in arrival order) until resume;
 * the caller re-kicks pump() after. cancel() drops them for good.
 */
public final class FramePump {
    public record Frame(String sessionId, JsonNode payload) {}

    private final ArrayDeque<Frame> queue = new ArrayDeque<>();
    private final Map<String, ArrayDeque<Frame>> held = new HashMap<>();
    private final Set<String> paused = new HashSet<>();

    public synchronized void push(String sessionId, List<JsonNode> frames) {
        ArrayDeque<Frame> target = paused.contains(sessionId)
            ? held.computeIfAbsent(sessionId, k -> new ArrayDeque<>())
            : queue;
        for (JsonNode frame : frames) target.addLast(new Frame(sessionId, frame));
    }

    public synchronized void pause(String sessionId) {
        paused.add(sessionId);
    }

    /** Parks nothing new; releases held frames so the next pump() sees them. */
    public synchronized void resume(String sessionId) {
        paused.remove(sessionId);
        ArrayDeque<Frame> h = held.remove(sessionId);
        if (h != null) queue.addAll(h);
    }

    /** Drops every frame of the session, queued or held (queue_control cancel). */
    public synchronized void cancel(String sessionId) {
        held.remove(sessionId);
        queue.removeIf(f -> f.sessionId().equals(sessionId));
    }

    /** Active (unpaused) frame count; held frames are excluded. */
    public synchronized int size() {
        return queue.size();
    }

    /**
     * Applies frames until the op cap or ms deadline. Frames of paused
     * sessions are parked, not applied.
     *
     * @return remaining active frame count (>0 means the caller must re-kick next tick)
     */
    public int pump(double mspt, int baseOps, long baseMs, BiConsumer<String, JsonNode> applyOne) {
        int budget = BudgetMath.opsForTick(baseOps, mspt);
        long deadline = System.nanoTime() + BudgetMath.msForTick(baseMs, mspt) * 1_000_000L;
        int done = 0;
        while (true) {
            Frame frame;
            synchronized (this) {
                while (true) {
                    frame = queue.pollFirst();
                    if (frame == null) return 0;
                    if (!paused.contains(frame.sessionId())) break;
                    held.computeIfAbsent(frame.sessionId(), k -> new ArrayDeque<>()).addLast(frame);
                }
                if (done >= budget || System.nanoTime() > deadline) {
                    queue.addFirst(frame);
                    return queue.size();
                }
            }
            applyOne.accept(frame.sessionId(), frame.payload());
            done++;
        }
    }
}
