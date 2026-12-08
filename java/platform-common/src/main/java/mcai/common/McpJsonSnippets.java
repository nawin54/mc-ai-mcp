package mcai.common;

import java.util.ArrayList;
import java.util.List;

/**
 * Copy-paste MCP server configs. HTTP flavors are native; stdio flavors use
 * the shipped bridge (bridge/mcp-bridge.mjs) so any client accepting
 * {command,args} works — the "universal" form.
 */
public final class McpJsonSnippets {
    private McpJsonSnippets() {}

    /** When true the token is replaced by <token> (safe to paste in docs/chat). */
    public record Opts(boolean maskToken) {
        public static Opts masked() { return new Opts(true); }
        public static Opts real() { return new Opts(false); }
    }

    public static String build(String flavor, String url, String token, Opts opts) {
        return build(flavor, url, token, opts, null, null);
    }

    public static String build(String flavor, String url, String token, Opts opts,
                               String bridgePath, String tokenFilePath) {
        String t = opts.maskToken() ? "<token>" : token;
        String name = "mc-ai-mcp";
        return switch (flavor) {
            case "http", "generic" -> """
                {"mcpServers":{"%s":{"type":"http","url":"%s","headers":{"Authorization":"Bearer %s"}}}}
                """.formatted(name, url, t).trim();
            case "cursor" -> """
                {"mcpServers":{"%s":{"url":"%s","headers":{"Authorization":"Bearer %s"}}}}
                """.formatted(name, url, t).trim();
            case "vscode" -> """
                {"servers":{"%s":{"type":"http","url":"%s","headers":{"Authorization":"Bearer %s"}}}}
                """.formatted(name, url, t).trim();
            case "claude", "stdio" -> """
                {"mcpServers":{"%s":{"command":"node","args":["%%LOCALAPPDATA%%\\\\mc-ai-mcp\\\\mcp-bridge.mjs","--url","%s","--token","%s"]}}}
                """.formatted(name, url, t).trim();
            case "stdio-tokenfile" -> """
                {"mcpServers":{"%s":{"command":"node","args":["%%LOCALAPPDATA%%\\\\mc-ai-mcp\\\\mcp-bridge.mjs","--url","%s","--token-file","%%LOCALAPPDATA%%\\\\mc-ai-mcp\\\\token.txt"]}}}
                """.formatted(name, url).trim();
            case "stdio-env" -> """
                {"mcpServers":{"%s":{"command":"node","args":["%%LOCALAPPDATA%%\\\\mc-ai-mcp\\\\mcp-bridge.mjs","--url","%s"],"env":{"MCP_TOKEN":"%s"}}}}
                """.formatted(name, url, t).trim();
            case "windows-bat" -> """
                {"mcpServers":{"%s":{"command":"cmd.exe","args":["/c","%%LOCALAPPDATA%%\\\\mc-ai-mcp\\\\bridge.bat"]}}}
                """.formatted(name).trim();
            case "codex" -> """
                [mcp_servers.%s]
                url = "%s"
                bearer_token = "%s"
                """.formatted(name, url, t).trim();
            case "bridge-file" -> {
                if (bridgePath == null || tokenFilePath == null) {
                    throw new IllegalArgumentException("bridge-file requires bridgePath and tokenFilePath");
                }
                yield """
                    {"mcpServers":{"%s":{"command":"node","args":["%s","--url","%s","--token-file","%s"]}}}
                    """.formatted(name, jsonEscape(bridgePath), jsonEscape(url), jsonEscape(tokenFilePath)).trim();
            }
            default -> throw new IllegalArgumentException("unknown flavor: " + flavor);
        };
    }

    private static String jsonEscape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    public static List<String> flavors() {
        return List.of("http", "cursor", "vscode", "claude", "stdio-tokenfile", "stdio-env", "windows-bat", "codex");
    }

    /** LAN IPv4 candidates for the endpoint URL (server-owner convenience). */
    public static List<String> localUrlCandidates(int port) {
        List<String> urls = new ArrayList<>();
        try {
            var interfaces = java.net.NetworkInterface.getNetworkInterfaces();
            for (var nic : java.util.Collections.list(interfaces)) {
                if (!nic.isUp() || nic.isLoopback()) continue;
                for (var addr : java.util.Collections.list(nic.getInetAddresses())) {
                    if (addr instanceof java.net.Inet4Address && !addr.isLoopbackAddress()) {
                        urls.add("http://" + addr.getHostAddress() + ":" + port + "/mcp");
                    }
                }
            }
        } catch (java.net.SocketException ignored) {
            // best effort only
        }
        urls.add("http://127.0.0.1:" + port + "/mcp (same machine as the AI host)");
        return urls;
    }
}
