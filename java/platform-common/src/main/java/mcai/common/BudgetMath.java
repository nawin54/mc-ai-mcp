package mcai.common;

/** Dual budget math: halve both caps when the server is struggling (MSPT above 40). */
public final class BudgetMath {
    public static final double MSPT_THRESHOLD = 40.0;
    public static final int MIN_OPS = 64;

    private BudgetMath() {}

    public static int opsForTick(int baseOps, double mspt) {
        return mspt <= MSPT_THRESHOLD ? Math.max(MIN_OPS, baseOps) : Math.max(MIN_OPS, baseOps / 2);
    }

    public static long msForTick(long baseMs, double mspt) {
        return mspt <= MSPT_THRESHOLD ? Math.max(1, baseMs) : Math.max(1, baseMs / 2);
    }
}
