package mcai.paper;

import java.util.ArrayList;
import java.util.List;
import mcai.common.BridgeInstaller;
import mcai.common.McpJsonSnippets;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;

/** Admin emergency panel + easy-install setup. Building itself is MCP-tool driven. */
public final class Commands implements CommandExecutor, TabCompleter {
    public static final String PERMISSION = "mc-ai-mcp.admin";

    private final PaperPlugin plugin;

    public Commands(PaperPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission(PERMISSION)) return List.of();
        if (args.length == 1) {
            return filter(args[0], "setup", "status", "version", "config", "test", "ai", "build", "plan", "access", "queue", "session", "undo");
        }
        if (args.length == 2) {
            return switch (args[0].toLowerCase()) {
                case "setup" -> filter(args[1], "rotate");
                case "config" -> filter(args[1], "reload", "json", "deny");
                case "ai" -> filter(args[1], "mode", "base_url", "api_key", "model", "effort", "vision", "approval");
                case "plan" -> filter(args[1], "approve", "deny", "accept", "cancel", "demo");
                case "access" -> filter(args[1], "askeverytime", "autoapprove", "fullaccess");
                default -> List.of();
            };
        }
        if (args.length == 3) {
            if ("config".equalsIgnoreCase(args[0]) && "json".equalsIgnoreCase(args[1])) {
                return filter(args[2], "http", "cursor", "vscode", "claude", "windows-bat", "codex");
            }
            if ("config".equalsIgnoreCase(args[0]) && "deny".equalsIgnoreCase(args[1])) {
                return filter(args[2], "list", "add", "remove");
            }
            if ("ai".equalsIgnoreCase(args[0])) {
                return switch (args[1].toLowerCase()) {
                    case "mode" -> filter(args[2], "direct", "off");
                    case "vision" -> filter(args[2], "ir", "heightmap", "topdown_png");
                    case "effort" -> filter(args[2], "off", "low", "medium", "high");
                    case "approval" -> filter(args[2], "true", "false");
                    default -> List.of();
                };
            }
        }
        if (args.length == 4 && "config".equalsIgnoreCase(args[0]) && "deny".equalsIgnoreCase(args[1])
            && "remove".equalsIgnoreCase(args[2])) {
            return filter(args[3], plugin.deniedBlocks().toArray(String[]::new));
        }
        return List.of();
    }

    private static List<String> filter(String prefix, String... options) {
        String p = prefix.toLowerCase();
        List<String> out = new ArrayList<>();
        for (String o : options) if (o.startsWith(p)) out.add(o);
        return out;
    }

    /** Click-to-copy chat line for players; plain label + value on console. */
    private static void sendCopyLine(CommandSender sender, String label, String copyValue) {
        if (sender instanceof org.bukkit.entity.Player player) {
            net.md_5.bungee.api.chat.TextComponent c = new net.md_5.bungee.api.chat.TextComponent(label);
            c.setColor(net.md_5.bungee.api.ChatColor.AQUA);
            c.setClickEvent(new net.md_5.bungee.api.chat.ClickEvent(
                net.md_5.bungee.api.chat.ClickEvent.Action.COPY_TO_CLIPBOARD, copyValue));
            c.setHoverEvent(new net.md_5.bungee.api.chat.HoverEvent(
                net.md_5.bungee.api.chat.HoverEvent.Action.SHOW_TEXT,
                new net.md_5.bungee.api.chat.ComponentBuilder("click to copy").create()));
            player.spigot().sendMessage(c);
        } else {
            sender.sendMessage(label + " -> " + copyValue);
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        // Plan decisions are requester-or-op; every other subcommand stays admin-only.
        boolean planDecision = args.length >= 2 && "plan".equalsIgnoreCase(args[0])
            && ("approve".equalsIgnoreCase(args[1]) || "deny".equalsIgnoreCase(args[1]));
        if (!planDecision && !sender.hasPermission(PERMISSION)) {
            sender.sendMessage("mc-ai-mcp: permission denied");
            return true;
        }
        String sub = args.length == 0 ? "status" : args[0].toLowerCase();
        switch (sub) {
            case "version" -> sender.sendMessage("mc-ai-mcp adapter " + plugin.version());
            case "status" -> sender.sendMessage(plugin.statusLine());
            case "setup" -> setup(sender, args);
            case "config" -> {
                if (args.length >= 2 && "reload".equalsIgnoreCase(args[1])) {
                    plugin.reloadAdapterConfig();
                    sender.sendMessage("mc-ai-mcp: config reloaded");
                } else if (args.length >= 2 && "json".equalsIgnoreCase(args[1])) {
                    configJson(sender, args.length >= 3 ? args[2] : "http");
                } else if (args.length >= 2 && "deny".equalsIgnoreCase(args[1])) {
                    denyConfig(sender, args);
                } else {
                    sender.sendMessage("usage: /aibuild config <reload|json [flavor]|deny <list|add <id>|remove <id>>>");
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
            case "plan" -> planControl(sender, args);
            case "access" -> access(sender, args);
            case "queue", "session", "undo" ->
                sender.sendMessage("mc-ai-mcp: " + sub + " is controlled MCP-side in v1 (server: queue_control/session_end/undo_last tools)");
            default -> sender.sendMessage("usage: /aibuild <setup [rotate]|config <reload|json [flavor]|deny <list|add <id>|remove <id>>>|test|ai <mode|base_url|api_key|model|effort|vision|approval> <value>|build \"<prompt>\"|plan <approve <id>|deny <id>|accept|cancel|demo>|access <askeverytime|autoapprove|fullaccess>|status|version>");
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
        String httpJson = McpJsonSnippets.build("http", url, token, McpJsonSnippets.Opts.real());
        sender.sendMessage("mc-ai-mcp: native HTTP JSON - click the line below to copy, then paste in your MCP client:");
        sendCopyLine(sender, "mc-ai-mcp: [Click to copy: MCP JSON (http)]", httpJson);
        String stdioJson;
        String stdioIntro;
        try {
            java.nio.file.Path dataDir = plugin.getDataFolder().toPath();
            stdioJson = McpJsonSnippets.build("bridge-file", url, "", McpJsonSnippets.Opts.real(),
                BridgeInstaller.install(dataDir.resolve("bridge")),
                dataDir.resolve("mcp-token.txt").toAbsolutePath().toString());
            stdioIntro = "mc-ai-mcp: stdio form (bridge installed automatically) - click to copy:";
        } catch (IllegalStateException e) {
            stdioJson = McpJsonSnippets.build("claude", url, token, McpJsonSnippets.Opts.real());
            stdioIntro = "mc-ai-mcp: stdio form (bridge install failed: " + e.getMessage() + ") - click to copy:";
        }
        sender.sendMessage(stdioIntro);
        sendCopyLine(sender, "mc-ai-mcp: [Click to copy: stdio JSON (bridge installed)]", stdioJson);
        sendCopyLine(sender, "mc-ai-mcp: [Click to copy: token only]", token);
        sender.sendMessage("mc-ai-mcp: more flavors: /aibuild config json <http|cursor|vscode|claude|windows-bat|codex>");
        sender.sendMessage("mc-ai-mcp: the lines above are sent only to you (and the server console); "
            + "rotate anytime with /aibuild setup rotate");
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

    /** /aibuild config deny list|add <id>|remove <id> — persisted to config.properties. */
    private void denyConfig(CommandSender sender, String[] args) {
        String action = args.length >= 3 ? args[2].toLowerCase() : "list";
        String id = args.length >= 4 ? args[3].toLowerCase() : null;
        try {
            mcai.core.DeniedBlocks.CommandResult r = mcai.core.DeniedBlocks.command(plugin.deniedBlocks(), action, id);
            if (r.changed()) {
                String err = plugin.saveDeniedBlocks(r.blocks());
                if (err != null) {
                    sender.sendMessage(err);
                    return;
                }
            }
            sender.sendMessage("mc-ai-mcp: " + r.message());
        } catch (IllegalArgumentException e) {
            sender.sendMessage("mc-ai-mcp: " + e.getMessage());
        }
    }

    private void aiSetting(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage("usage: /aibuild ai <mode|base_url|api_key|model|effort|vision> <value>");
            return;
        }
        String key = args[1].toLowerCase();
        String value = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length)).trim();
        if (key.equals("mode") || key.equals("vision") || key.equals("effort") || key.equals("approval")) {
            value = value.toLowerCase();
        }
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
            case "approval" -> {
                if (!value.equals("true") && !value.equals("false")) {
                    sender.sendMessage("mc-ai-mcp: ai approval must be true or false");
                    return;
                }
            }
            case "vision" -> {
                if (!value.equals("ir") && !value.equals("heightmap") && !value.equals("topdown_png")) {
                    sender.sendMessage("mc-ai-mcp: vision must be ir, heightmap or topdown_png");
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
                + "(plaintext, admin-only file; the server console also logs player-issued commands, so prefer editing the file over typing the key in chat). Prefer embedded+agent or broker mode for stronger isolation.");
        }
        if (key.equals("mode") && value.equals("direct")) {
            sender.sendMessage("mc-ai-mcp: direct mode enabled; set base_url, api_key, model, then /aibuild build \"...\"");
            sender.sendMessage("mc-ai-mcp: plans ask for Accept/Cancel first (ai approval=true by default; "
                + "/aibuild ai approval false to build immediately)");
        }
    }

    /** /aibuild plan accept|cancel|approve <id>|deny <id>|demo - approval UX + command fallback. */
    private void planControl(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage("usage: /aibuild plan <approve <plan_id>|deny <plan_id>|accept|cancel|demo>");
            return;
        }
        switch (args[1].toLowerCase()) {
            case "approve" -> {
                if (args.length < 3) {
                    sender.sendMessage("usage: /aibuild plan approve <plan_id>");
                    return;
                }
                plugin.decidePendingPlan(sender, args[2], true);
            }
            case "deny" -> {
                if (args.length < 3) {
                    sender.sendMessage("usage: /aibuild plan deny <plan_id>");
                    return;
                }
                plugin.decidePendingPlan(sender, args[2], false);
            }
            case "accept" -> plugin.decidePlan(sender, true);
            case "cancel" -> plugin.decidePlan(sender, false);
            case "demo" -> plugin.runDemoPlan(sender);
            default -> sender.sendMessage("usage: /aibuild plan <approve <plan_id>|deny <plan_id>|accept|cancel|demo>");
        }
    }

    /** /aibuild access [mode] - op-only policy switch; no arg prints mode + source. */
    private void access(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage("mc-ai-mcp: access mode = " + plugin.accessMode().id()
                + " (source: " + plugin.accessModeSource() + ")");
            return;
        }
        mcai.core.AccessMode mode = mcai.core.AccessMode.parse(args[1]);
        if (mode == null) {
            sender.sendMessage("mc-ai-mcp: access mode must be askeverytime, autoapprove or fullaccess");
            return;
        }
        sender.sendMessage(plugin.saveAccessMode(mode, sender.getName()));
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
