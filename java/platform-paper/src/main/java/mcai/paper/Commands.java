package mcai.paper;

import mcai.common.McpJsonSnippets;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;

/** Admin emergency panel + easy-install setup. Building itself is MCP-tool driven. */
public final class Commands implements CommandExecutor {
    public static final String PERMISSION = "mc-ai-mcp.admin";

    private final PaperPlugin plugin;

    public Commands(PaperPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            sender.sendMessage("mc-ai-mcp: permission denied");
            return true;
        }
        String sub = args.length == 0 ? "status" : args[0].toLowerCase();
        switch (sub) {
            case "version" -> sender.sendMessage("mc-ai-mcp adapter " + plugin.getPluginMeta().getVersion());
            case "status" -> sender.sendMessage(plugin.statusLine());
            case "setup" -> setup(sender, args);
            case "config" -> {
                if (args.length >= 2 && "reload".equalsIgnoreCase(args[1])) {
                    plugin.reloadAdapterConfig();
                    sender.sendMessage("mc-ai-mcp: config reloaded");
                } else if (args.length >= 2 && "json".equalsIgnoreCase(args[1])) {
                    configJson(sender, args.length >= 3 ? args[2] : "http");
                } else {
                    sender.sendMessage("usage: /aibuild config <reload|json [flavor]>");
                }
            }
            case "test" -> testEndpoint(sender);
            case "ai" -> aiSetting(sender, args);
            case "build" -> {
                if (args.length < 2) {
                    sender.sendMessage("usage: /aibuild build \"<what to build>\"");
                } else {
                    String prompt = String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length));
                    plugin.runDirectBuild(sender, prompt);
                }
            }
            case "queue", "session", "undo" ->
                sender.sendMessage("mc-ai-mcp: " + sub + " is controlled MCP-side in v1 (server: queue_control/session_end/undo_last tools)");
            default -> sender.sendMessage("usage: /aibuild <setup [rotate]|config json [flavor]|test|ai <mode|base_url|api_key|model|effort|vision> <value>|build \"<prompt>\"|status|version>");
        }
        return true;
    }

    private void setup(CommandSender sender, String[] args) {
        if (!plugin.isEmbedded()) {
            sender.sendMessage("mc-ai-mcp: embedded mode is off. Set MC_AI_EMBEDDED=true (or embedded-mcp=true in config.properties) and restart.");
            return;
        }
        boolean rotate = args.length >= 2 && "rotate".equalsIgnoreCase(args[1]);
        String token = rotate ? plugin.rotateEmbeddedToken() : plugin.embeddedToken();
        if (rotate) sender.sendMessage("mc-ai-mcp: token rotated (old token no longer works).");

        String url = plugin.embeddedBaseUrl();
        sender.sendMessage("mc-ai-mcp: MCP endpoint = " + url);
        sender.sendMessage("mc-ai-mcp: LAN candidates (use the one AI can reach):");
        for (String u : McpJsonSnippets.localUrlCandidates(plugin.embeddedPort())) {
            sender.sendMessage("  - " + u);
        }
        sender.sendMessage("mc-ai-mcp: paste this into your MCP client (native HTTP):");
        sender.sendMessage(McpJsonSnippets.build("http", url, token, McpJsonSnippets.Opts.real()));
        sender.sendMessage("mc-ai-mcp: universal stdio form (works with command+args clients):");
        sender.sendMessage(McpJsonSnippets.build("claude", url, token, McpJsonSnippets.Opts.real()));
        sender.sendMessage("mc-ai-mcp: more flavors: /aibuild config json <http|cursor|vscode|claude|windows-bat|codex>");
        sender.sendMessage("mc-ai-mcp: keep the token private; rotate anytime with /aibuild setup rotate");
    }

    private void configJson(CommandSender sender, String flavor) {
        if (!plugin.isEmbedded()) {
            sender.sendMessage("mc-ai-mcp: embedded mode is off (MC_AI_EMBEDDED=true).");
            return;
        }
        try {
            sender.sendMessage(McpJsonSnippets.build(flavor, plugin.embeddedBaseUrl(), "", McpJsonSnippets.Opts.masked()));
        } catch (IllegalArgumentException e) {
            sender.sendMessage("mc-ai-mcp: flavors = " + String.join(", ", McpJsonSnippets.flavors()));
        }
    }

    private void aiSetting(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage("usage: /aibuild ai <mode|base_url|api_key|model|effort|vision> <value>");
            return;
        }
        String key = args[1].toLowerCase();
        String value = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length)).trim();
        switch (key) {
            case "mode" -> {
                if (!value.equals("direct") && !value.equals("off")) {
                    sender.sendMessage("mc-ai-mcp: ai mode must be direct or off");
                    return;
                }
            }
            case "base_url", "model" -> { }
            case "api_key" -> { }
            case "effort" -> {
                try {
                    mcai.core.ai.EffortMap.parse(value);
                } catch (IllegalArgumentException e) {
                    sender.sendMessage("mc-ai-mcp: " + e.getMessage());
                    return;
                }
            }
            case "vision" -> {
                if (!value.equals("ir") && !value.equals("heightmap")) {
                    sender.sendMessage("mc-ai-mcp: vision must be ir or heightmap (topdown_png is Java Phase 4)");
                    return;
                }
            }
            default -> {
                sender.sendMessage("mc-ai-mcp: unknown ai key " + key);
                return;
            }
        }
        sender.sendMessage(plugin.saveAiSetting(key, value));
        if (key.equals("api_key")) {
            sender.sendMessage("mc-ai-mcp: WARNING - direct-AI api_key is stored in plugins/mc-ai-mcp/config.properties "
                + "(plaintext, admin-only file). Prefer embedded+agent or broker mode for stronger isolation.");
        }
        if (key.equals("mode") && value.equals("direct")) {
            sender.sendMessage("mc-ai-mcp: direct mode enabled; set base_url, api_key, model, then /aibuild build \"...\"");
        }
    }

    private void testEndpoint(CommandSender sender) {
        if (!plugin.isEmbedded()) {
            sender.sendMessage("mc-ai-mcp: embedded mode is off (MC_AI_EMBEDDED=true).");
            return;
        }
        String url = plugin.embeddedBaseUrl();
        String token = plugin.embeddedToken();
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            String result;
            try {
                var client = java.net.http.HttpClient.newHttpClient();
                var req = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                    .header("content-type", "application/json")
                    .header("authorization", "Bearer " + token)
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}"))
                    .build();
                var res = client.send(req, java.net.http.HttpResponse.BodyHandlers.ofString());
                result = res.statusCode() == 200
                    ? "OK (" + res.statusCode() + ", " + res.body().length() + " bytes)"
                    : "FAIL (HTTP " + res.statusCode() + ")";
            } catch (Exception e) {
                result = "FAIL (" + e.getClass().getSimpleName() + ")";
            }
            final String msg = "mc-ai-mcp: endpoint test " + result;
            plugin.getServer().getScheduler().runTask(plugin, () -> sender.sendMessage(msg));
        });
    }
}
