package mcai.core;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Optional;

/**
 * Adapter-side (guardrail layer 2) op validation against the session extent.
 * Reject codes mirror the TS layer-1 codes so both layers speak one vocabulary.
 */
public final class OpValidator {
    public record Result(boolean ok, Optional<String> rejectCode, Optional<String> reason) {
        static Result success() { return new Result(true, Optional.empty(), Optional.empty()); }
        static Result failure(String code, String reason) {
            return new Result(false, Optional.of(code), Optional.of(reason));
        }
    }

    private final long maxOpsPerOp;

    public OpValidator(long maxOpsPerOp) {
        this.maxOpsPerOp = maxOpsPerOp;
    }

    public Result validate(Op op, Bounds extent) {
        JsonNode p = op.payload();
        Bounds box = boundsOf(p, "box")
            .or(() -> boundsOf(p, "region"))
            .or(() -> boundsOf(p, "src"))
            .or(() -> boundsOfMinMax(p))
            .orElse(null);
        if (box != null && !extent.contains(box)) {
            return Result.failure("out_of_extent", "op bounds outside session extent");
        }
        if (box != null && box.volume() > maxOpsPerOp) {
            return Result.failure("op_too_large", "op volume " + box.volume() + " exceeds cap " + maxOpsPerOp);
        }
        if (op.type() == null) {
            return Result.failure("unknown_type", "missing op type");
        }
        return Result.success();
    }

    private static Optional<Bounds> boundsOf(JsonNode payload, String field) {
        JsonNode n = payload.get(field);
        if (n == null || !n.isObject()) return Optional.empty();
        JsonNode min = n.get("min");
        JsonNode max = n.get("max");
        if (min == null || max == null || !min.isArray() || !max.isArray()) return Optional.empty();
        return Optional.of(Bounds.ofCorners(
            min.get(0).asInt(), min.get(1).asInt(), min.get(2).asInt(),
            max.get(0).asInt(), max.get(1).asInt(), max.get(2).asInt()));
    }

    private static Optional<Bounds> boundsOfMinMax(JsonNode payload) {
        JsonNode min = payload.get("min");
        JsonNode max = payload.get("max");
        if (min == null || max == null || !min.isArray() || !max.isArray()) return Optional.empty();
        return Optional.of(Bounds.ofCorners(
            min.get(0).asInt(), min.get(1).asInt(), min.get(2).asInt(),
            max.get(0).asInt(), max.get(1).asInt(), max.get(2).asInt()));
    }
}
