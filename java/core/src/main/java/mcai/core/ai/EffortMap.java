package mcai.core.ai;

/** Semantic effort (game-side enum) -> provider params; parity with the TS broker table. */
public final class EffortMap {
    public enum Effort { OFF, LOW, MED, HIGH, MAX }

    public record Params(String reasoningEffort, int maxOutputTokens) {}

    private EffortMap() {}

    public static Params of(Effort effort) {
        return switch (effort) {
            case OFF -> new Params(null, 1024);
            case LOW -> new Params("low", 2048);
            case MED -> new Params("medium", 4096);
            case HIGH -> new Params("high", 8192);
            case MAX -> new Params("high", 16384);
        };
    }

    public static Effort parse(String raw) {
        if (raw == null || raw.isBlank()) return Effort.OFF;
        return switch (raw.trim().toLowerCase()) {
            case "off" -> Effort.OFF;
            case "low" -> Effort.LOW;
            case "med", "medium" -> Effort.MED;
            case "high" -> Effort.HIGH;
            case "max" -> Effort.MAX;
            default -> throw new IllegalArgumentException("effort must be off|low|med|high|max, got " + raw);
        };
    }
}
