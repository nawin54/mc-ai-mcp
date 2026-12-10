package mcai.core.control;

/** User-visible action failure with a stable error code (e.g. unknown_player, invalid_item). */
public final class ActionError extends RuntimeException {
    private final String code;

    public ActionError(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
