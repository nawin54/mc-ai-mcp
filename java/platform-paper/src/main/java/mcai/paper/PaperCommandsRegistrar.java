package mcai.paper;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;

/**
 * Paper/Folia-only command registration. Loaded reflectively so Spigot (which
 * lacks the Paper lifecycle classes) can still link PaperPlugin.
 */
public final class PaperCommandsRegistrar {
    private PaperCommandsRegistrar() {}

    public static void register(PaperPlugin plugin) {
        plugin.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event ->
            event.registrar().register(
                Commands.literal("aibuild")
                    .requires(src -> src.getSender().hasPermission(adminPermission()))
                    .executes(ctx -> run(plugin, ctx, new String[0]))
                    .then(Commands.argument("args", StringArgumentType.greedyString())
                        .executes(ctx -> run(plugin, ctx,
                            StringArgumentType.getString(ctx, "args").trim().split("\\s+"))))
                    .build()));
    }

    private static String adminPermission() {
        return mcai.paper.Commands.PERMISSION;
    }

    private static int run(PaperPlugin plugin, CommandContext<CommandSourceStack> ctx, String[] args) {
        new mcai.paper.Commands(plugin).onCommand(ctx.getSource().getSender(), null, "aibuild", args);
        return 1;
    }
}
