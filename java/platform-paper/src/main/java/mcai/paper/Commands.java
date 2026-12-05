package mcai.paper;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;

/** Admin-only emergency panel. Building itself is MCP-tool driven; these are human controls. */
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
            case "config" -> {
                if (args.length >= 2 && "reload".equalsIgnoreCase(args[1])) {
                    plugin.reloadAdapterConfig();
                    sender.sendMessage("mc-ai-mcp: config reloaded");
                } else {
                    sender.sendMessage("usage: /aibuild config reload");
                }
            }
            case "queue", "session", "undo" ->
                sender.sendMessage("mc-ai-mcp: " + sub + " is controlled MCP-side in v1 (server: queue_control/session_end/undo_last tools)");
            default -> sender.sendMessage("usage: /aibuild <status|version|config reload|queue|session|undo>");
        }
        return true;
    }
}
