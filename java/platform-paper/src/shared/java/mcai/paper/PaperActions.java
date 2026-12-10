package mcai.paper;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import mcai.core.control.ActionError;
import mcai.core.control.Providers;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Bukkit implementation of the opt-in action tools. Every call marshals to the
 * main thread; failures surface as {@link ActionError} with stable codes.
 * Folia is not wired (regionised schedulers) - the capability stays false.
 */
public final class PaperActions implements Providers.Actions {
    private final JavaPlugin plugin;

    public PaperActions(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    private Player player(String name) {
        Player p = plugin.getServer().getPlayerExact(name);
        if (p == null) throw new ActionError("unknown_player", "player not online: " + name);
        return p;
    }

    private World world() {
        var worlds = plugin.getServer().getWorlds();
        if (worlds.isEmpty()) throw new ActionError("no_world", "no world loaded");
        return worlds.get(0);
    }

    private <T> T onMainThread(Callable<T> work) {
        try {
            Future<T> f = plugin.getServer().getScheduler().callSyncMethod(plugin, work);
            return f.get(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ActionError("action_failed", "interrupted");
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof ActionError ae) throw ae;
            throw new ActionError("action_failed", cause == null ? "world thread error" : String.valueOf(cause.getMessage()));
        } catch (java.util.concurrent.TimeoutException e) {
            throw new ActionError("action_failed", "world thread timed out");
        }
    }

    private static String pathOf(String namespaced) {
        String id = namespaced.contains(":") ? namespaced.substring(namespaced.indexOf(':') + 1) : namespaced;
        return id.replace('.', '_').replace('/', '_').toUpperCase(Locale.ROOT);
    }

    private static Sound toBukkitSound(String id) {
        String path = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
        try {
            return Sound.valueOf(path.toUpperCase(Locale.ROOT).replace('.', '_').replace('/', '_'));
        } catch (IllegalArgumentException | LinkageError e) {
            // Paper 1.21.3+ may turn Sound into a registry-backed interface
            // (NoSuchMethodError / IncompatibleClassChangeError are LinkageErrors).
            try {
                Class<?> keyClass = Class.forName("org.bukkit.NamespacedKey");
                Object key = keyClass.getMethod("fromString", String.class).invoke(null, id);
                Object registry = Class.forName("org.bukkit.Registry").getField("SOUND_EVENT").get(null);
                Object sound = registry.getClass().getMethod("get", keyClass).invoke(registry, key);
                if (sound instanceof Sound s) return s;
            } catch (ReflectiveOperationException ignored) {
                // fall through to the error below
            }
            throw new ActionError("invalid_sound", "unknown sound: " + id);
        }
    }

    @Override
    public void teleport(String player, double x, double y, double z) {
        onMainThread(() -> {
            Player p = player(player);
            Location loc = p.getLocation().clone();
            loc.setX(x + 0.5);
            loc.setY(y);
            loc.setZ(z + 0.5);
            p.teleport(loc);
            return null;
        });
    }

    @Override
    public int give(String player, String item, int count) {
        return onMainThread(() -> {
            Player p = player(player);
            Material mat = Material.matchMaterial(pathOf(item).toLowerCase(Locale.ROOT));
            if (mat == null || !mat.isItem()) throw new ActionError("invalid_item", "unknown item: " + item);
            Map<Integer, ItemStack> leftover = p.getInventory().addItem(new ItemStack(mat, count));
            if (!leftover.isEmpty()) {
                // All-or-nothing: remove what did fit before failing.
                int placed = count - leftover.values().stream().mapToInt(ItemStack::getAmount).sum();
                if (placed > 0) p.getInventory().removeItem(new ItemStack(mat, placed));
                throw new ActionError("inventory_full", "inventory cannot hold " + count + "x " + item);
            }
            return count;
        });
    }

    @Override
    public void message(String player, String message) {
        onMainThread(() -> {
            player(player).sendMessage(message);
            return null;
        });
    }

    @Override
    public void time(long ticks) {
        onMainThread(() -> {
            world().setTime(ticks);
            return null;
        });
    }

    @Override
    public void weather(String weather, Integer durationSeconds) {
        onMainThread(() -> {
            World w = world();
            boolean rain = "rain".equals(weather) || "thunder".equals(weather);
            w.setStorm(rain);
            w.setThundering("thunder".equals(weather));
            if (durationSeconds != null && rain) {
                plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                    w.setStorm(false);
                    w.setThundering(false);
                }, durationSeconds * 20L);
            }
            return null;
        });
    }

    @Override
    public void sound(String sound, String player, double[] pos) {
        onMainThread(() -> {
            Sound snd = toBukkitSound(sound);
            if (player != null) {
                Player p = player(player);
                p.playSound(p.getLocation(), snd, 1.0f, 1.0f);
            } else {
                World w = world();
                w.playSound(new Location(w, pos[0] + 0.5, pos[1], pos[2] + 0.5), snd, 1.0f, 1.0f);
            }
            return null;
        });
    }
}
