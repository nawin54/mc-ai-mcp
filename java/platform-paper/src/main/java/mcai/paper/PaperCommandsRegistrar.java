package mcai.paper;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import java.util.List;

/**
 * Paper/Folia-only command registration. Loaded reflectively so Spigot (which
 * lacks the Paper lifecycle classes) can still link PaperPlugin.
 */
public final class PaperCommandsRegistrar {
    private PaperCommandsRegistrar() {}

    private static final SuggestionProvider<CommandSourceStack> FLAVORS = (ctx, b) -> {
        for (String f : List.of("http", "cursor", "vscode", "claude", "windows-bat", "codex")) b.suggest(f);
        return b.buildFuture();
    };

    private static final SuggestionProvider<CommandSourceStack> ACCESS_MODES = (ctx, b) -> {
        for (String m : List.of("askeverytime", "autoapprove", "fullaccess")) b.suggest(m);
        return b.buildFuture();
    };

    private static final SuggestionProvider<CommandSourceStack> AI_KEYS = (ctx, b) -> {
        for (String k : List.of("mode", "base_url", "api_key", "model", "effort", "vision", "approval")) b.suggest(k);
        return b.buildFuture();
    };


    private static final SuggestionProvider<CommandSourceStack> AI_VALUES = (ctx, b) -> {
        String k = ctx.getArgument("key", String.class);
        if ("mode".equals(k)) { b.suggest("direct"); b.suggest("off"); }
        else if ("vision".equals(k)) { b.suggest("ir"); b.suggest("heightmap"); b.suggest("topdown_png"); }
        else if ("effort".equals(k)) { b.suggest("off"); b.suggest("low"); b.suggest("medium"); b.suggest("high"); }
        else if ("approval".equals(k)) { b.suggest("true"); b.suggest("false"); }
        return b.buildFuture();
    };

    public static void register(PaperPlugin plugin) {
        plugin.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event ->
            event.registrar().register(
                Commands.literal("aibuild")
                    .requires(src -> src.getSender().hasPermission(adminPermission())
                        || (src.getSender() instanceof org.bukkit.entity.Player p && plugin.hasPendingPlanFor(p.getName())))
                    .executes(ctx -> run(plugin, ctx, new String[] { "status" }))
                    .then(leaf(plugin, "status"))
                    .then(leaf(plugin, "version"))
                    .then(leaf(plugin, "test"))
                    .then(Commands.literal("access")
                        .executes(ctx -> run(plugin, ctx, new String[] { "access" }))
                        .then(Commands.argument("mode", StringArgumentType.word())
                            .suggests(ACCESS_MODES)
                            .executes(ctx -> run(plugin, ctx,
                                new String[] { "access", StringArgumentType.getString(ctx, "mode") }))))
                    .then(leaf(plugin, "queue"))
                    .then(leaf(plugin, "session"))
                    .then(leaf(plugin, "undo"))
                    .then(Commands.literal("setup")
                        .executes(ctx -> run(plugin, ctx, new String[] { "setup" }))
                        .then(Commands.literal("rotate")
                            .executes(ctx -> run(plugin, ctx, new String[] { "setup", "rotate" }))))
                    .then(Commands.literal("config")
                        .executes(ctx -> run(plugin, ctx, new String[] { "config" }))
                        .then(Commands.literal("reload")
                            .executes(ctx -> run(plugin, ctx, new String[] { "config", "reload" })))
                        .then(Commands.literal("json")
                            .executes(ctx -> run(plugin, ctx, new String[] { "config", "json" }))
                            .then(Commands.argument("flavor", StringArgumentType.word())
                                .suggests(FLAVORS)
                                .executes(ctx -> run(plugin, ctx,
                                    new String[] { "config", "json", StringArgumentType.getString(ctx, "flavor") }))))
                        .then(Commands.literal("deny")
                            .executes(ctx -> run(plugin, ctx, new String[] { "config", "deny", "list" }))
                            .then(Commands.literal("list")
                                .executes(ctx -> run(plugin, ctx, new String[] { "config", "deny", "list" })))
                            .then(Commands.literal("add")
                                .then(Commands.argument("id", StringArgumentType.greedyString())
                                    .executes(ctx -> run(plugin, ctx,
                                        new String[] { "config", "deny", "add", StringArgumentType.getString(ctx, "id") }))))
                            .then(Commands.literal("remove")
                                .then(Commands.argument("id", StringArgumentType.greedyString())
                                    .suggests((ctx, b) -> {
                                        for (String id : plugin.deniedBlocks()) b.suggest(id);
                                        return b.buildFuture();
                                    })
                                    .executes(ctx -> run(plugin, ctx,
                                        new String[] { "config", "deny", "remove", StringArgumentType.getString(ctx, "id") }))))))
                    .then(Commands.literal("ai")
                        .then(Commands.argument("key", StringArgumentType.word())
                            .suggests(AI_KEYS)
                            .then(Commands.argument("value", StringArgumentType.greedyString())
                                .suggests(AI_VALUES)
                                .executes(ctx -> run(plugin, ctx,
                                    new String[] { "ai", StringArgumentType.getString(ctx, "key"),
                                        StringArgumentType.getString(ctx, "value") })))))
                    .then(Commands.literal("build")
                        .then(Commands.argument("prompt", StringArgumentType.greedyString())
                            .executes(ctx -> run(plugin, ctx,
                                ("build " + StringArgumentType.getString(ctx, "prompt")).split("\\s+")))))
                    .then(Commands.literal("plan")
                        .executes(ctx -> run(plugin, ctx, new String[] { "plan" }))
                        .then(Commands.literal("approve")
                            .then(Commands.argument("plan_id", StringArgumentType.word())
                                .executes(ctx -> run(plugin, ctx,
                                    new String[] { "plan", "approve", StringArgumentType.getString(ctx, "plan_id") }))))
                        .then(Commands.literal("deny")
                            .then(Commands.argument("plan_id", StringArgumentType.word())
                                .executes(ctx -> run(plugin, ctx,
                                    new String[] { "plan", "deny", StringArgumentType.getString(ctx, "plan_id") }))))
                        .then(Commands.literal("accept")
                            .executes(ctx -> run(plugin, ctx, new String[] { "plan", "accept" })))
                        .then(Commands.literal("cancel")
                            .executes(ctx -> run(plugin, ctx, new String[] { "plan", "cancel" })))
                        .then(Commands.literal("demo")
                            .executes(ctx -> run(plugin, ctx, new String[] { "plan", "demo" }))))
                    .build()));
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> leaf(
            PaperPlugin plugin, String name) {
        return Commands.literal(name).executes(ctx -> run(plugin, ctx, new String[] { name }));
    }

    private static String adminPermission() {
        return mcai.paper.Commands.PERMISSION;
    }

    private static int run(PaperPlugin plugin, CommandContext<CommandSourceStack> ctx, String[] args) {
        new mcai.paper.Commands(plugin).onCommand(ctx.getSource().getSender(), null, "aibuild", args);
        return 1;
    }
}
