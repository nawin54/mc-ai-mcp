package mcai.common;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayDeque;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * FIFO pump for broker frames (WS dispatch batches). Adapters push incoming
 * frames from the network thread; the server tick pumps them with the same
 * BudgetMath caps and reschedules while frames remain.
 */
public final class FramePump {
    public record Frame(String sessionId, JsonNode payload) {}

    private final ArrayDeque<Frame> queue = new ArrayDeque<>();

    public synchronized void push(String sessionId, List<JsonNode> frames) {
        for (JsonNode frame : frames) queue.addLast(new Frame(sessionId, frame));
    }

    public synchronized int size() {
        return queue.size();
    }

    /**
     * Applies frames until the op cap or ms deadline.
     *
     * @return remaining frame count (>0 means the caller must re-kick next tick)
     */
    public int pump(double mspt, int baseOps, long baseMs, BiConsumer<String, JsonNode> applyOne) {
        int budget = BudgetMath.opsForTick(baseOps, mspt);
        long deadline = System.nanoTime() + BudgetMath.msForTick(baseMs, mspt) * 1_000_000L;
        int done = 0;
        while (true) {
            Frame frame;
            synchronized (this) {
                if (queue.isEmpty()) return 0;
                if (done >= budget || System.nanoTime() > deadline) return queue.size();
                frame = queue.pollFirst();
            }
            applyOne.accept(frame.sessionId(), frame.payload());
            done++;
        }
    }
}
