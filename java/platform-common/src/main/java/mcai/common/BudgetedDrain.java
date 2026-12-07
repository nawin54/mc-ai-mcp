package mcai.common;

import java.util.List;
import mcai.core.control.OpJournal;

/**
 * Tick-budgeted journal drain shared by all adapters. Applies queued ops until
 * the BudgetMath op cap or the ms deadline; the remainder is re-kicked for the
 * next tick instead of blocking the server thread.
 */
public final class BudgetedDrain {
    public interface Applier {
        void apply(String sessionId, OpJournal.JOp op);
    }

    public interface Rekick {
        void kick(String sessionId);
    }

    private BudgetedDrain() {}

    /** @return number of ops applied this pass; paused sessions apply nothing and get no re-kick */
    public static int drain(OpJournal journal, String sessionId, double mspt,
                            int baseOps, long baseMs, Applier applier, Rekick rekick) {
        if (journal.isPaused(sessionId)) return 0;
        int budget = BudgetMath.opsForTick(baseOps, mspt);
        long deadline = System.nanoTime() + BudgetMath.msForTick(baseMs, mspt) * 1_000_000L;
        List<OpJournal.JOp> queued = journal.queued(sessionId);
        int done = 0;
        for (OpJournal.JOp op : queued) {
            if (done >= budget || System.nanoTime() > deadline) break;
            applier.apply(sessionId, op);
            done++;
        }
        if (done < queued.size()) rekick.kick(sessionId);
        return done;
    }
}
