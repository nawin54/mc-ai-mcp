package mcai.core.control;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Per-session approval plans (v0.15.0). Limits: 1 pending plan per session,
 * 16 plans per session, TTL 120 s for a pending plan. The plan is the audit
 * unit for askeverytime/autoapprove; payloads stay in memory only and are
 * cleared on session_end.
 */
public final class PlanRegistry {
    public static final int MAX_PENDING_PER_SESSION = 1;
    public static final int MAX_PLANS_PER_SESSION = 16;
    public static final int MAX_OPS_PER_BATCH = 256;
    public static final int MAX_BATCHES = 64;
    public static final int MAX_ACTIONS = 16;
    public static final int MAX_NBT_WRITES = NbtOps.MAX_PLAN_WRITES;
    public static final int MAX_SUMMARY = 512;
    public static final long TTL_MS = 120_000L;

    public enum Status {
        PENDING, APPROVED, DENIED, EXPIRED, EXECUTED, FAILED;

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** One typed action call inside a plan (tool + validated args, no session_id). */
    public record ActionCall(String tool, ObjectNode args) {}

    /** Thrown for user-visible plan failures; {@code code} is a stable machine code. */
    public static final class PlanException extends RuntimeException {
        private final String code;

        public PlanException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    public static final class Plan {
        private final String id;
        private final String sessionId;
        private final String requester;
        private final String summary;
        private final List<JsonNode> opsBatches;
        private final List<ActionCall> actions;
        private final List<NbtOps.Write> nbtWrites;
        private final int opsTotal;
        private final long createdAt;
        private final long expiresAt;
        private Status status = Status.PENDING;
        private int executed;
        private int remaining;
        private int actionsExecuted;
        private int nbtExecuted;
        private int errorIndex = -1;
        private String firstError;
        private long updatedAt;
        private boolean expiryNotice;

        private Plan(String id, String sessionId, String requester, String summary,
                     List<JsonNode> opsBatches, List<ActionCall> actions, List<NbtOps.Write> nbtWrites,
                     int opsTotal, long createdAt, long expiresAt) {
            this.id = id;
            this.sessionId = sessionId;
            this.requester = requester;
            this.summary = summary;
            this.opsBatches = List.copyOf(opsBatches);
            this.actions = List.copyOf(actions);
            this.nbtWrites = List.copyOf(nbtWrites);
            this.opsTotal = opsTotal;
            this.createdAt = createdAt;
            this.expiresAt = expiresAt;
            this.remaining = opsTotal;
            this.updatedAt = createdAt;
        }

        public String id() { return id; }
        public String sessionId() { return sessionId; }
        public String requester() { return requester; }
        public String summary() { return summary; }
        public List<JsonNode> opsBatches() { return opsBatches; }
        public List<ActionCall> actions() { return actions; }
        public List<NbtOps.Write> nbtWrites() { return nbtWrites; }
        public int opsTotal() { return opsTotal; }
        public int batches() { return opsBatches.size(); }
        public int actionsTotal() { return actions.size(); }
        public int nbtTotal() { return nbtWrites.size(); }
        public long createdAt() { return createdAt; }
        public long expiresAt() { return expiresAt; }
        public long updatedAt() { return updatedAt; }
        public Status status() { return status; }
        public int executed() { return executed; }
        public int remaining() { return remaining; }
        public int actionsExecuted() { return actionsExecuted; }
        public int nbtExecuted() { return nbtExecuted; }
        /** Absolute ops index of the first failed op, or -1 (actions/other failures). */
        public int errorIndex() { return errorIndex; }
        public String firstError() { return firstError; }

        private void markApproved(long now) {
            status = Status.APPROVED;
            updatedAt = now;
        }

        private void markDenied(long now) {
            status = Status.DENIED;
            remaining = opsTotal - executed;
            updatedAt = now;
        }

        private void markExpired(long now) {
            status = Status.EXPIRED;
            remaining = opsTotal - executed;
            updatedAt = now;
            expiryNotice = true;
        }

        /** True once after a lazy TTL expiry (audit hook); later calls return false. */
        public boolean consumeExpiryNotice() {
            boolean notice = expiryNotice;
            expiryNotice = false;
            return notice;
        }

        private void markExecuted(int executedOps, int nbtDone, int executedActions, long now) {
            status = Status.EXECUTED;
            executed = executedOps;
            remaining = opsTotal - executedOps;
            nbtExecuted = nbtDone;
            actionsExecuted = executedActions;
            updatedAt = now;
        }

        private void markFailed(int executedOps, int nbtDone, int executedActions, int failedIndex,
                                String error, long now) {
            status = Status.FAILED;
            executed = executedOps;
            remaining = opsTotal - executedOps;
            nbtExecuted = nbtDone;
            actionsExecuted = executedActions;
            errorIndex = failedIndex;
            firstError = error;
            updatedAt = now;
        }
    }

    private final Map<String, Plan> plans = new LinkedHashMap<>();

    /** Creates a pending plan after enforcing the per-session pending/total limits. */
    public synchronized Plan create(String sessionId, String requester, String summary,
                                    List<JsonNode> opsBatches, List<ActionCall> actions,
                                    List<NbtOps.Write> nbtWrites, long now) {
        int count = 0;
        boolean pending = false;
        for (Plan p : plans.values()) {
            if (!p.sessionId().equals(sessionId)) continue;
            expireIfDue(p, now);
            count++;
            if (p.status() == Status.PENDING) pending = true;
        }
        if (pending) {
            throw new PlanException("pending_plan_exists", "session already has a pending plan; decide it first");
        }
        if (count >= MAX_PLANS_PER_SESSION) {
            throw new PlanException("plan_limit", "session already has " + MAX_PLANS_PER_SESSION + " plans");
        }
        int opsTotal = 0;
        for (JsonNode batch : opsBatches) opsTotal += batch.size();
        Plan p = new Plan(UUID.randomUUID().toString(), sessionId, requester == null ? "" : requester,
            summary, opsBatches, actions, nbtWrites, opsTotal, now, now + TTL_MS);
        plans.put(p.id(), p);
        return p;
    }

    /** Returns the plan with lazy TTL expiry applied, or null for an unknown id. */
    public synchronized Plan get(String planId, long now) {
        Plan p = plans.get(planId);
        if (p == null) return null;
        expireIfDue(p, now);
        return p;
    }

    /** Returns a still-pending plan the actor (requester or op) may decide. */
    public synchronized Plan requirePending(String planId, String actor, boolean op, long now) {
        Plan p = plans.get(planId);
        if (p == null) throw new PlanException("plan_not_found", "unknown plan: " + planId);
        expireIfDue(p, now);
        if (p.status() == Status.EXPIRED) {
            throw new PlanException("plan_expired", "plan " + planId + " expired before a decision");
        }
        if (p.status() != Status.PENDING) {
            throw new PlanException("plan_not_pending", "plan " + planId + " is already " + p.status().id());
        }
        if (!op && (p.requester().isEmpty() || !p.requester().equalsIgnoreCase(actor))) {
            throw new PlanException("plan_forbidden", "only the requester or an op may decide plan " + planId);
        }
        return p;
    }

    public synchronized void approve(Plan p, long now) {
        p.markApproved(now);
    }

    public synchronized void deny(Plan p, long now) {
        p.markDenied(now);
    }

    public synchronized void executed(Plan p, int executedOps, int nbtDone, int executedActions, long now) {
        p.markExecuted(executedOps, nbtDone, executedActions, now);
    }

    public synchronized void failed(Plan p, int executedOps, int nbtDone, int executedActions, int failedIndex,
                                    String error, long now) {
        p.markFailed(executedOps, nbtDone, executedActions, failedIndex, error, now);
    }

    /** True when an online-plan requester still has a pending plan (used by command gating). */
    public synchronized boolean hasPendingRequester(String playerName, long now) {
        if (playerName == null || playerName.isEmpty()) return false;
        for (Plan p : plans.values()) {
            expireIfDue(p, now);
            if (p.status() == Status.PENDING && p.requester().equalsIgnoreCase(playerName)) return true;
        }
        return false;
    }

    public synchronized int count(String sessionId) {
        int n = 0;
        for (Plan p : plans.values()) if (p.sessionId().equals(sessionId)) n++;
        return n;
    }

    /** Drops every plan of a session (session_end). */
    public synchronized void clear(String sessionId) {
        List<String> ids = new ArrayList<>();
        for (Plan p : plans.values()) if (p.sessionId().equals(sessionId)) ids.add(p.id());
        for (String id : ids) plans.remove(id);
    }

    public synchronized void clearAll() {
        plans.clear();
    }

    private static boolean expireIfDue(Plan p, long now) {
        if (p.status() == Status.PENDING && now > p.expiresAt()) {
            p.markExpired(now);
            return true;
        }
        return false;
    }
}
