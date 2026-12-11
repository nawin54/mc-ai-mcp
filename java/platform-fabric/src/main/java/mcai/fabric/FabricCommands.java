package mcai.fabric;

import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import mcai.common.BridgeInstaller;
import mcai.common.McpJsonSnippets;
import mcai.core.ai.EffortMap;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.Text;

/** /aibuild admin panel mirroring the Paper UX (level-2 permission). */
public final class FabricCommands {
    private final FabricMod mod;

    public FabricCommands(FabricMod mod) {
        this.mod = mod;
    }

    public void register(CommandDispatcher<ServerCommandSource> dispatcher) {
        dispatcher.register(literal("aibuild")
            .requires(src -> src.hasPermissionLevel(2))
            .then(literal("status").executes(ctx -> reply(ctx, mod.statusLine())))
            .then(literal("version").executes(ctx -> reply(ctx, "mc-ai-mcp adapter " + FabricMod.VERSION)))
            .then(literal("setup")
                .executes(ctx -> setup(ctx, false))
                .then(literal("rotate").executes(ctx -> setup(ctx, true))))
            .then(literal("config")
                .then(literal("reload").executes(ctx -> {
                    mod.reloadAdapterConfig();
                    return reply(ctx, "mc-ai-mcp: config reloaded");
                }))
                .then(literal("json")
                    .executes(ctx -> configJson(ctx, "http"))
                    .then(argument("flavor", StringArgumentType.word())
                        .executes(ctx -> configJson(ctx, StringArgumentType.getString(ctx, "flavor")))))
                .then(literal("deny")
                    .executes(ctx -> deny(ctx, "list", null))
                    .then(literal("list").executes(ctx -> deny(ctx, "list", null)))
                    .then(literal("add")
                        .then(argument("id", StringArgumentType.greedyString())
                            .executes(ctx -> deny(ctx, "add", StringArgumentType.getString(ctx, "id")))))
                    .then(literal("remove")
                        .then(argument("id", StringArgumentType.greedyString())
                            .suggests((c2, b) -> {
                                for (String id : mod.deniedBlocks()) b.suggest(id);
                                return b.buildFuture();
                            })
                            .executes(ctx -> deny(ctx, "remove", StringArgumentType.getString(ctx, "id")))))))
            .then(literal("test").executes(this::testEndpoint))
            .then(literal("access")
                .executes(ctx -> access(ctx, null))
                .then(argument("mode", StringArgumentType.word())
                    .suggests((c2, b) -> {
                        b.suggest("askeverytime");
                        b.suggest("autoapprove");
                        b.suggest("fullaccess");
                        return b.buildFuture();
                    })
                    .executes(ctx -> access(ctx, StringArgumentType.getString(ctx, "mode")))))
            .then(literal("ai")
                .then(argument("key", StringArgumentType.word())
                    .then(argument("value", StringArgumentType.greedyString())
                        .suggests((c2, b) -> {
                                String k = c2.getArgument("key", String.class);
                                if ("mode".equals(k)) { b.suggest("direct"); b.suggest("off"); }
                                else if ("vision".equals(k)) { b.suggest("ir"); b.suggest("heightmap"); b.suggest("topdown_png"); }
                                else if ("effort".equals(k)) { b.suggest("off"); b.suggest("low"); b.suggest("medium"); b.suggest("high"); }
                                return b.buildFuture();
                            })
                        .executes(this::aiSetting))))
            .then(literal("build")
                .then(argument("prompt", StringArgumentType.greedyString())
                    .executes(ctx -> {
                        mod.runDirectBuild(ctx.getSource(), StringArgumentType.getString(ctx, "prompt"));
                        return 1;
                    })))
            .then(literal("plan")
                .then(literal("approve")
                    .then(argument("id", StringArgumentType.word())
                        .executes(ctx -> decidePlan(ctx, true, StringArgumentType.getString(ctx, "id")))))
                .then(literal("deny")
                    .then(argument("id", StringArgumentType.word())
                        .executes(ctx -> decidePlan(ctx, false, StringArgumentType.getString(ctx, "id"))))))
            .then(literal("queue").executes(ctx ->
                reply(ctx, "mc-ai-mcp: queue is controlled MCP-side (queue_control tool)")))
            .then(literal("session").executes(ctx ->
                reply(ctx, "mc-ai-mcp: session is controlled MCP-side (session_start/session_end tools)")))
            .then(literal("undo").executes(ctx ->
                reply(ctx, "mc-ai-mcp: undo is controlled MCP-side (undo_last tool)"))));
        dispatcher.register(literal("aibuildplan")
            .then(literal("approve")
                .then(argument("id", StringArgumentType.word())
                    .executes(ctx -> decidePlan(ctx, true, StringArgumentType.getString(ctx, "id")))))
            .then(literal("deny")
                .then(argument("id", StringArgumentType.word())
                    .executes(ctx -> decidePlan(ctx, false, StringArgumentType.getString(ctx, "id"))))));
    }

    private int setup(CommandContext<ServerCommandSource> ctx, boolean rotate) {
        if (!mod.isEmbedded()) {
            return reply(ctx, "mc-ai-mcp: embedded mode is off. Set embedded-mcp=true in "
                + "config/mc-ai-mcp/config.properties and restart.");
        }
        String token = rotate ? mod.rotateEmbeddedToken() : mod.embeddedToken();
        if (rotate) reply(ctx, "mc-ai-mcp: token rotated (old token no longer works).");
        String url = mod.embeddedBaseUrl();
        reply(ctx, "mc-ai-mcp: MCP endpoint = " + url);
        reply(ctx, "mc-ai-mcp: LAN candidates (use the one the AI can reach):");
        for (String u : McpJsonSnippets.localUrlCandidates(mod.embeddedPort())) {
            reply(ctx, "  - " + u);
        }
        reply(ctx, "mc-ai-mcp: native HTTP JSON - click the line below to copy, then paste in your MCP client:");
        String httpJson = McpJsonSnippets.build("http", url, token, McpJsonSnippets.Opts.real());
        replyCopy(ctx, "mc-ai-mcp: [Click to copy: MCP JSON (http)]", httpJson);
        String stdioJson;
        String stdioIntro;
        try {
            java.nio.file.Path base = net.fabricmc.loader.api.FabricLoader.getInstance()
                .getConfigDir().resolve("mc-ai-mcp");
            stdioJson = McpJsonSnippets.build("bridge-file", url, "", McpJsonSnippets.Opts.real(),
                BridgeInstaller.install(base.resolve("bridge")),
                base.resolve("mcp-token.txt").toAbsolutePath().toString());
            stdioIntro = "mc-ai-mcp: stdio form (bridge installed automatically) - click to copy:";
        } catch (IllegalStateException e) {
            stdioJson = McpJsonSnippets.build("claude", url, token, McpJsonSnippets.Opts.real());
            stdioIntro = "mc-ai-mcp: stdio form (bridge install failed: " + e.getMessage() + ") - click to copy:";
        }
        reply(ctx, stdioIntro);
        replyCopy(ctx, "mc-ai-mcp: [Click to copy: stdio JSON (bridge installed)]", stdioJson);
        replyCopy(ctx, "mc-ai-mcp: [Click to copy: token only]", token);
        reply(ctx, "mc-ai-mcp: more flavors: /aibuild config json <http|cursor|vscode|claude|windows-bat|codex>");
        reply(ctx, "mc-ai-mcp: the lines above are sent only to you (and the server console); token file: config/mc-ai-mcp/mcp-token.txt");
        return 1;
    }

    private int configJson(CommandContext<ServerCommandSource> ctx, String flavor) {
        if (!mod.isEmbedded()) {
            return reply(ctx, "mc-ai-mcp: embedded mode is off (embedded-mcp=true).");
        }
        try {
            reply(ctx, McpJsonSnippets.build(flavor, mod.embeddedBaseUrl(), "", McpJsonSnippets.Opts.masked()));
        } catch (IllegalArgumentException e) {
            reply(ctx, "mc-ai-mcp: flavors = " + String.join(", ", McpJsonSnippets.flavors()));
        }
        return 1;
    }

    /** /aibuild config deny list|add <id>|remove <id> — persisted to config.properties. */
    private int deny(CommandContext<ServerCommandSource> ctx, String action, String id) {
        try {
            mcai.core.DeniedBlocks.CommandResult r = mcai.core.DeniedBlocks.command(mod.deniedBlocks(), action, id);
            if (r.changed()) {
                String err = mod.saveDeniedBlocks(r.blocks());
                if (err != null) return reply(ctx, err);
            }
            return reply(ctx, "mc-ai-mcp: " + r.message());
        } catch (IllegalArgumentException e) {
            return reply(ctx, "mc-ai-mcp: " + e.getMessage());
        }
    }

    private int aiSetting(CommandContext<ServerCommandSource> ctx) {
        String key = StringArgumentType.getString(ctx, "key").toLowerCase();
        String value = StringArgumentType.getString(ctx, "value").trim();
        if (key.equals("mode") || key.equals("vision") || key.equals("effort")) value = value.toLowerCase();
        switch (key) {
            case "mode" -> {
                if (!value.equals("direct") && !value.equals("off")) {
                    return reply(ctx, "mc-ai-mcp: ai mode must be direct or off");
                }
            }
            case "base_url", "model", "api_key" -> { }
            case "effort" -> {
                try {
                    EffortMap.parse(value);
                } catch (IllegalArgumentException e) {
                    return reply(ctx, "mc-ai-mcp: " + e.getMessage());
                }
            }
            case "vision" -> {
                if (!value.equals("ir") && !value.equals("heightmap") && !value.equals("topdown_png")) {
                    return reply(ctx, "mc-ai-mcp: vision must be ir, heightmap or topdown_png");
                }
            }
            default -> {
                return reply(ctx, "mc-ai-mcp: unknown ai key " + key);
            }
        }
        reply(ctx, mod.saveAiSetting(key, value));
        if (key.equals("api_key")) {
            reply(ctx, "mc-ai-mcp: WARNING - direct-AI api_key is stored in config/mc-ai-mcp/config.properties "
                + "(plaintext, admin-only file; the server console also logs player-issued commands, so prefer editing the file over typing the key in chat). Prefer embedded+agent or broker mode.");
        }
        if (key.equals("mode") && value.equals("direct")) {
            reply(ctx, "mc-ai-mcp: direct mode enabled; set base_url, api_key, model, then /aibuild build \"...\"");
        }
        return 1;
    }

    /** /aibuild access [mode] - op-only policy switch; no arg prints mode + source. */
    private int access(CommandContext<ServerCommandSource> ctx, String raw) {
        if (raw == null) {
            return reply(ctx, "mc-ai-mcp: access mode = " + mod.accessMode().id()
                + " (source: " + mod.accessModeSource() + ")");
        }
        mcai.core.AccessMode mode = mcai.core.AccessMode.parse(raw);
        if (mode == null) {
            return reply(ctx, "mc-ai-mcp: access mode must be askeverytime, autoapprove or fullaccess");
        }
        return reply(ctx, mod.saveAccessMode(mode, ctx.getSource().getName()));
    }

    /** /aibuild plan approve|deny and the requester-accessible /aibuildplan: router enforces requester-or-op. */
    private int decidePlan(CommandContext<ServerCommandSource> ctx, boolean approve, String id) {
        ServerCommandSource src = ctx.getSource();
        String actor = src.getEntity() == null ? "console" : src.getEntity().getName().getString();
        boolean op = src.getEntity() == null || src.hasPermissionLevel(2);
        return reply(ctx, mod.decidePlan(actor, op, id, approve));
    }

    private int testEndpoint(CommandContext<ServerCommandSource> ctx) {
        if (!mod.isEmbedded()) {
            return reply(ctx, "mc-ai-mcp: embedded mode is off (embedded-mcp=true).");
        }
        String url = mod.embeddedBaseUrl();
        String token = mod.embeddedToken();
        var src = ctx.getSource();
        var server = src.getServer();
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            String result;
            try {
                HttpClient client = HttpClient.newHttpClient();
                HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .header("content-type", "application/json")
                    .header("authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}"))
                    .build();
                HttpResponse<String> res = client.send(req, HttpResponse.BodyHandlers.ofString());
                result = res.statusCode() == 200
                    ? "OK (" + res.statusCode() + ", " + res.body().length() + " bytes)"
                    : "FAIL (HTTP " + res.statusCode() + ")";
            } catch (Exception e) {
                result = "FAIL (" + e.getClass().getSimpleName() + ")";
            }
            final String msg = "mc-ai-mcp: endpoint test " + result;
            server.execute(() -> src.sendFeedback(() -> Text.literal(msg), false));
        });
        return 1;
    }

    private static int replyCopy(CommandContext<ServerCommandSource> ctx, String label, String value) {
        if (ctx.getSource().getEntity() == null) {
            ctx.getSource().sendFeedback(() -> Text.literal(label + " -> " + value), false);
            return 1;
        }
        Text text = Text.literal(label).styled(style -> style.withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, value)));
        ctx.getSource().sendFeedback(() -> text, false);
        return 1;
    }

    private static int reply(CommandContext<ServerCommandSource> ctx, String message) {
        ctx.getSource().sendFeedback(() -> Text.literal(message), false);
        return 1;
    }
}
