package mcai.core;

import com.fasterxml.jackson.databind.JsonNode;

/** One queued build op: monotonic seq, type, JSON payload mirroring the MCP tool args. */
public record Op(long seq, OpType type, JsonNode payload) {
    public enum OpType {
        FILL_BOX, SET_BLOCK, CLONE_REGION, PASTE_TEMPLATE, SAVE_TEMPLATE, CLEAR_FOUNDATION, UNDO_LAST;

        public static OpType fromWire(String wire) {
            return switch (wire) {
                case "fill_box" -> FILL_BOX;
                case "set_block" -> SET_BLOCK;
                case "clone_region" -> CLONE_REGION;
                case "paste_template" -> PASTE_TEMPLATE;
                case "save_template" -> SAVE_TEMPLATE;
                case "clear_foundation" -> CLEAR_FOUNDATION;
                case "undo_last" -> UNDO_LAST;
                default -> throw new IllegalArgumentException("unknown op type: " + wire);
            };
        }
    }
}
