package mcai.fabric;

import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import mcai.common.Reflect;
import mcai.core.control.ActionError;
import mcai.core.control.Providers;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

/**
 * Opt-in action executor for the Fabric family. Uses the vanilla command
 * dispatcher for world mutations (args are strictly typed, so no injection
 * surface) and survives Yarn renames via {@link Reflect}.
 */
public final class FabricActions implements Providers.Actions {
    private final Supplier<MinecraftServer> server;

    public FabricActions(Supplier<MinecraftServer> server) {
        this.server = server;
    }

    private MinecraftServer srv() {
        MinecraftServer s = server.get();
        if (s == null) throw new ActionError("action_failed", "server not ready");
        return s;
    }

    private ServerPlayerEntity player(String name) {
        ServerPlayerEntity p = srv().getPlayerManager().getPlayer(name);
        if (p == null) throw new ActionError("unknown_player", "player not online: " + name);
        return p;
    }

    private <T> T onServerThread(Callable<T> work) {
        CompletableFuture<T> f = new CompletableFuture<>();
        srv().execute(() -> {
            try {
                f.complete(work.call());
            } catch (Throwable t) {
                f.completeExceptionally(t);
            }
        });
        try {
            return f.get(5, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof ActionError ae) throw ae;
            throw new ActionError("action_failed", cause == null ? "server thread error" : String.valueOf(cause.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ActionError("action_failed", "interrupted");
        } catch (java.util.concurrent.TimeoutException e) {
            throw new ActionError("action_failed", "server thread timed out");
        }
    }

    /** Runs one pre-built vanilla command on the server thread; 0/failed => ActionError. */
    private int runCommand(String command) {
        MinecraftServer s = srv();
        Object manager = Reflect.call(s, new String[]{"getCommandManager", "getCommands"});
        Object source = Reflect.call(s, new String[]{"getCommandSource"});
        if (manager == null || source == null) {
            throw new ActionError("adapter_unsupported", "command dispatcher unavailable");
        }
        Object silent = Reflect.call(source, new String[]{"withSilent"});
        Object out = Reflect.call(manager, new String[]{"executeWithPrefix", "performPrefixedCommand"},
            silent == null ? source : silent, command);
        int n = out instanceof Number num ? num.intValue() : 1;
        if (n <= 0) throw new ActionError("action_failed", "command rejected: " + command);
        return n;
    }

    @Override
    public void teleport(String player, double x, double y, double z) {
        onServerThread(() -> {
            player(player);
            return runCommand("tp " + player + " "
                + fmt(x + 0.5) + " " + fmt(y) + " " + fmt(z + 0.5));
        });
    }

    @Override
    public int give(String player, String item, int count) {
        return onServerThread(() -> {
            player(player);
            runCommand("give " + player + " " + item + " " + count);
            return count;
        });
    }

    @Override
    public void message(String player, String message) {
        onServerThread(() -> {
            ServerPlayerEntity p = player(player);
            Object out = Reflect.call(p, new String[]{"sendMessage"}, Text.literal(message));
            if (out == null) throw new ActionError("adapter_unsupported", "sendMessage unavailable");
            return null;
        });
    }

    @Override
    public void time(long ticks) {
        onServerThread(() -> runCommand("time set " + ticks));
    }

    @Override
    public void weather(String weather, Integer durationSeconds) {
        onServerThread(() -> runCommand("weather " + weather
            + (durationSeconds == null ? "" : " " + durationSeconds)));
    }

    @Override
    public void sound(String sound, String player, double[] pos) {
        onServerThread(() -> {
            if (player != null) {
                player(player);
                return runCommand("playsound " + sound + " master " + player + " 1 1");
            }
            return runCommand("playsound " + sound + " master @a "
                + fmt(pos[0] + 0.5) + " " + fmt(pos[1]) + " " + fmt(pos[2] + 0.5) + " 1 1");
        });
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }
}
