package mcai.common;

/**
 * Single-line JSON timing logs at INFO. Metadata only: op type, seq, outcome
 * and durations. Never log payload contents, tokens or player data.
 */
public final class TimingLog {
    private static final System.Logger LOG = System.getLogger("mcai.timing");

    private TimingLog() {}

    public static void opApply(long ts, long seq, String type, boolean ok, String reason, long ms, long blocks) {
        StringBuilder b = new StringBuilder(192);
        b.append("{\"level\":\"INFO\",\"kind\":\"mcai.timing\",\"side\":\"adapter\",\"ev\":\"op_apply\"")
            .append(",\"ts\":").append(ts)
            .append(",\"seq\":").append(seq)
            .append(",\"op\":\"").append(esc(type)).append('"')
            .append(",\"ok\":").append(ok)
            .append(",\"ms\":").append(ms);
        if (blocks >= 0) b.append(",\"blocks\":").append(blocks);
        if (reason != null) b.append(",\"reason\":\"").append(esc(reason)).append('"');
        b.append('}');
        LOG.log(System.Logger.Level.INFO, b.toString());
    }

    private static String esc(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20) b.append(' ');
            else b.append(c);
        }
        return b.toString();
    }
}
