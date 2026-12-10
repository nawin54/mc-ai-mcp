package mcai.paper;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pending direct-AI plans, one per owner (player UUID or "console"), TTL 60s.
 * Accept/cancel only resolve the caller's own plan, so another player's click
 * or command can never touch someone else's build (T-078).
 */
public final class PlanApprovals {
    public static final long TTL_MS = 60_000L;

    public record Pending(String owner, String sessionId, List<PlanDraft.Step> steps,
                          PlanDraft.Summary summary, int disallowed, long expiresAt) {}

    public enum Status { OK, EXPIRED, NONE }

    public record Decision(Status status, Pending plan) {}

    private final Map<String, Pending> byOwner = new HashMap<>();

    /** Forgets the owner's previous plan; its timeout task no-ops via expireIfCurrent. */
    public synchronized void offer(Pending pending) {
        byOwner.put(pending.owner(), pending);
    }

    public synchronized Decision take(String owner, long now) {
        Pending p = byOwner.get(owner);
        if (p == null) return new Decision(Status.NONE, null);
        byOwner.remove(owner);
        return new Decision(now > p.expiresAt() ? Status.EXPIRED : Status.OK, p);
    }

    /** True only when this exact plan is still pending (timeout notice path). */
    public synchronized boolean expireIfCurrent(String owner, Pending expected) {
        if (byOwner.get(owner) == expected) {
            byOwner.remove(owner);
            return true;
        }
        return false;
    }

    public synchronized int size() {
        return byOwner.size();
    }
}
