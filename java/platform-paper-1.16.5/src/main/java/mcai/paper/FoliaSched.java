package mcai.paper;

import org.bukkit.World;
import org.bukkit.plugin.Plugin;

/** Stub for legacy Paper builds: Folia probes never fire here, main-thread scheduling only. */
public final class FoliaSched {
    private FoliaSched() {}

    public static void startSampling(Plugin p, Runnable sample) {
        p.getServer().getScheduler().runTaskTimer(p, sample, 1L, 1L);
    }

    public static void runOnRegion(Plugin p, World w, int cx, int cz, Runnable task) {
        p.getServer().getScheduler().runTask(p, task);
    }

    public static void runOnRegionDelayed(Plugin p, World w, int cx, int cz, Runnable task, long delayTicks) {
        p.getServer().getScheduler().runTaskLater(p, task, delayTicks);
    }

    public static void runDelayedGlobal(Plugin p, Runnable task, long delayTicks) {
        p.getServer().getScheduler().runTaskLater(p, task, delayTicks);
    }
}
