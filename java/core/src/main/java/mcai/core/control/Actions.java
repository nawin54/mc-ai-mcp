package mcai.core.control;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Layer-2 validation + execution for the opt-in action tools; mirrors the TS
 * action schemas. Typed args only - there is no free-form command path.
 */
public final class Actions {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern PLAYER = Pattern.compile("[A-Za-z0-9_]{1,32}");
    private static final Pattern NAMESPACED = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final Set<String> TIMES = Set.of("day", "noon", "night", "midnight");
    private static final Set<String> WEATHER = Set.of("clear", "rain", "thunder");

    private Actions() {}

    /** Returns null when the typed args are valid, else a schema error message. */
    public static String validate(String tool, JsonNode a) {
        switch (tool) {
            case "teleport_player" -> {
                String err = player(a);
                if (err != null) return err;
                JsonNode pos = a.path("pos");
                if (!isPos(pos)) return "pos must be [x,y,z] ints";
                return null;
            }
            case "give_item" -> {
                String err = player(a);
                if (err != null) return err;
                if (!NAMESPACED.matcher(a.path("item").asText("")).matches()) return "item must be a namespaced id";
                JsonNode count = a.path("count");
                if (!count.isInt() || count.asInt() < 1 || count.asInt() > 64) return "count must be an int 1..64";
                return null;
            }
            case "send_message" -> {
                String err = player(a);
                if (err != null) return err;
                String message = a.path("message").asText("");
                if (message.isEmpty() || message.length() > 256) return "message must be 1..256 chars";
                return null;
            }
            case "set_time" -> {
                JsonNode t = a.path("time");
                if (t.isInt()) {
                    return t.asInt() >= 0 && t.asInt() <= 24000 ? null : "time ticks must be 0..24000";
                }
                if (t.isTextual() && TIMES.contains(t.asText())) return null;
                return "time must be day|noon|night|midnight or 0..24000 ticks";
            }
            case "set_weather" -> {
                if (!WEATHER.contains(a.path("weather").asText(""))) return "weather must be clear|rain|thunder";
                JsonNode d = a.path("duration_s");
                if (!d.isMissingNode() && !d.isNull()) {
                    if (!d.isInt() || d.asInt() < 1 || d.asInt() > 3600) return "duration_s must be an int 1..3600";
                }
                return null;
            }
            case "play_sound" -> {
                if (!NAMESPACED.matcher(a.path("sound").asText("")).matches()) return "sound must be a namespaced id";
                boolean hasPlayer = !a.path("player").asText("").isEmpty();
                boolean hasPos = isPos(a.path("pos"));
                if (hasPlayer == hasPos) return "exactly one of player or pos";
                if (hasPlayer) {
                    String err = player(a);
                    if (err != null) return err;
                }
                return null;
            }
            default -> {
                return "unknown action tool: " + tool;
            }
        }
    }

    /** Runs a validated action against the provider; throws ActionError/UnsupportedOperationException. */
    public static ObjectNode run(Providers.Actions provider, String tool, JsonNode a) {
        ObjectNode out = MAPPER.createObjectNode();
        out.put("ok", true);
        out.put("tool", tool);
        switch (tool) {
            case "teleport_player" -> {
                JsonNode pos = a.path("pos");
                provider.teleport(a.path("player").asText(), pos.get(0).asDouble(), pos.get(1).asDouble(), pos.get(2).asDouble());
                out.put("player", a.path("player").asText());
            }
            case "give_item" -> {
                int given = provider.give(a.path("player").asText(), a.path("item").asText(), a.path("count").asInt());
                out.put("player", a.path("player").asText());
                out.put("item", a.path("item").asText());
                out.put("count", given);
            }
            case "send_message" -> {
                provider.message(a.path("player").asText(), a.path("message").asText());
                out.put("player", a.path("player").asText());
            }
            case "set_time" -> {
                long ticks = timeTicks(a);
                provider.time(ticks);
                out.put("time", ticks);
            }
            case "set_weather" -> {
                String weather = a.path("weather").asText();
                Integer duration = a.path("duration_s").isNumber() ? a.path("duration_s").asInt() : null;
                provider.weather(weather, duration);
                out.put("weather", weather);
                if (duration != null) out.put("duration_s", duration);
            }
            case "play_sound" -> {
                String sound = a.path("sound").asText();
                String player = a.path("player").asText("");
                if (!player.isEmpty()) {
                    provider.sound(sound, player, null);
                    out.put("player", player);
                } else {
                    JsonNode pos = a.path("pos");
                    provider.sound(sound, null,
                        new double[]{pos.get(0).asDouble(), pos.get(1).asDouble(), pos.get(2).asDouble()});
                    ArrayNode arr = out.putArray("pos");
                    pos.forEach(arr::add);
                }
                out.put("sound", sound);
            }
            default -> throw new ActionError("unknown_tool", "unknown action tool: " + tool);
        }
        return out;
    }

    public static long timeTicks(JsonNode a) {
        JsonNode t = a.path("time");
        if (t.isNumber()) return t.asInt();
        return switch (t.asText()) {
            case "day" -> 1000L;
            case "noon" -> 6000L;
            case "night" -> 13000L;
            case "midnight" -> 18000L;
            default -> throw new ActionError("schema", "time must be day|noon|night|midnight or 0..24000 ticks");
        };
    }

    /** Compact, secret-free audit summary of typed action args. */
    public static String summarize(String tool, JsonNode a) {
        switch (tool) {
            case "teleport_player" -> {
                return "player=" + a.path("player").asText() + " pos=" + posText(a.path("pos"));
            }
            case "give_item" -> {
                return "player=" + a.path("player").asText() + " item=" + a.path("item").asText()
                    + " count=" + a.path("count").asInt();
            }
            case "send_message" -> {
                String message = a.path("message").asText();
                return "player=" + a.path("player").asText() + " message=\""
                    + (message.length() > 40 ? message.substring(0, 40) + "..." : message) + "\"";
            }
            case "set_time" -> {
                JsonNode t = a.path("time");
                return "time=" + (t.isNumber() ? String.valueOf(t.asInt()) : t.asText());
            }
            case "set_weather" -> {
                return "weather=" + a.path("weather").asText()
                    + (a.path("duration_s").isNumber() ? " duration_s=" + a.path("duration_s").asInt() : "");
            }
            case "play_sound" -> {
                String player = a.path("player").asText("");
                return "sound=" + a.path("sound").asText()
                    + (player.isEmpty() ? " pos=" + posText(a.path("pos")) : " player=" + player);
            }
            default -> {
                return "";
            }
        }
    }

    private static String player(JsonNode a) {
        String name = a.path("player").asText("");
        return PLAYER.matcher(name).matches() ? null : "player must be an online player name (1..32 [A-Za-z0-9_])";
    }

    private static boolean isPos(JsonNode pos) {
        return pos.isArray() && pos.size() == 3 && pos.get(0).isInt() && pos.get(1).isInt() && pos.get(2).isInt();
    }

    private static String posText(JsonNode pos) {
        if (!isPos(pos)) return "";
        return pos.get(0).asInt() + "," + pos.get(1).asInt() + "," + pos.get(2).asInt();
    }
}
