package mcai.paper;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

/** Folia scheduler bridge; only referenced when RegionizedServer is present. */
public final class FoliaSched {
    private FoliaSched() {}

    public static void startSampling(Plugin p, Runnable sample) {
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(p, task -> sample.run(), 1L, 1L);
    }

    public static void runOnRegion(Plugin p, World w, int cx, int cz, Runnable task) {
        Bukkit.getRegionScheduler().execute(p, w, cx, cz, task);
    }

    public static void runOnRegionDelayed(Plugin p, World w, int cx, int cz, Runnable task, long delayTicks) {
        Bukkit.getRegionScheduler().runDelayed(p, w, cx, cz, t -> task.run(), delayTicks);
    }

    public static void runDelayedGlobal(Plugin p, Runnable task, long delayTicks) {
        Bukkit.getGlobalRegionScheduler().runDelayed(p, t -> task.run(), delayTicks);
    }
}
