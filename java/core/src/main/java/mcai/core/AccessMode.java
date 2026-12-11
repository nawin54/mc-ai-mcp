package mcai.core;

/**
 * v0.15.0 access policy modes. Only {@link #FULL_ACCESS} allows direct
 * mutating tool calls; the other modes require an approved plan (T-100).
 */
public enum AccessMode {
    ASK_EVERY_TIME("askeverytime"),
    AUTO_APPROVE("autoapprove"),
    FULL_ACCESS("fullaccess");

    public static final String CONFIG_KEY = "access-mode";
    public static final String ENV_KEY = "MC_AI_ACCESS";

    /** Release default since v0.15.0: mutating calls require an approved plan unless the op opts into a looser mode. */
    public static final AccessMode DEVELOPMENT_DEFAULT = ASK_EVERY_TIME;

    private final String id;

    AccessMode(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    /** Case-insensitive, trimmed; null for null/unknown values. */
    public static AccessMode parse(String raw) {
        if (raw == null) return null;
        String v = raw.trim().toLowerCase(java.util.Locale.ROOT);
        for (AccessMode m : values()) {
            if (m.id.equals(v)) return m;
        }
        return null;
    }

    @Override
    public String toString() {
        return id;
    }
}
