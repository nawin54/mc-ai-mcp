package mcai.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class McpJsonSnippetsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String URL = "http://10.0.0.5:8877/mcp";
    private static final String TOKEN = "abc123";

    @Test
    void httpFlavorsAreValidJsonWithAuth() throws Exception {
        var http = MAPPER.readTree(McpJsonSnippets.build("http", URL, TOKEN, McpJsonSnippets.Opts.real()));
        assertEquals(URL, http.path("mcpServers").path("mc-ai-mcp").path("url").asText());
        assertEquals("Bearer " + TOKEN,
            http.path("mcpServers").path("mc-ai-mcp").path("headers").path("Authorization").asText());
        var cursor = MAPPER.readTree(McpJsonSnippets.build("cursor", URL, TOKEN, McpJsonSnippets.Opts.real()));
        assertEquals(URL, cursor.path("mcpServers").path("mc-ai-mcp").path("url").asText());
        var vscode = MAPPER.readTree(McpJsonSnippets.build("vscode", URL, TOKEN, McpJsonSnippets.Opts.real()));
        assertEquals(URL, vscode.path("servers").path("mc-ai-mcp").path("url").asText());
    }

    @Test
    void stdioInlineCarriesTokenAndMasking() throws Exception {
        var real = MAPPER.readTree(McpJsonSnippets.build("claude", URL, TOKEN, McpJsonSnippets.Opts.real()));
        String args = real.path("mcpServers").path("mc-ai-mcp").path("args").toString();
        assertTrue(args.contains("--token"));
        assertTrue(args.contains(TOKEN));
        var masked = MAPPER.readTree(McpJsonSnippets.build("claude", URL, TOKEN, McpJsonSnippets.Opts.masked()));
        assertFalse(masked.path("mcpServers").path("mc-ai-mcp").path("args").toString().contains(TOKEN));
        assertTrue(masked.path("mcpServers").path("mc-ai-mcp").path("args").toString().contains("<token>"));
    }

    @Test
    void stdioVariantsAndUniversalForms() throws Exception {
        var tokenfile = MAPPER.readTree(McpJsonSnippets.build("stdio-tokenfile", URL, TOKEN, McpJsonSnippets.Opts.masked()));
        assertTrue(tokenfile.path("mcpServers").path("mc-ai-mcp").path("args").toString().contains("--token-file"));
        var env = MAPPER.readTree(McpJsonSnippets.build("stdio-env", URL, TOKEN, McpJsonSnippets.Opts.real()));
        assertEquals(TOKEN, env.path("mcpServers").path("mc-ai-mcp").path("env").path("MCP_TOKEN").asText());
        var bat = MAPPER.readTree(McpJsonSnippets.build("windows-bat", URL, TOKEN, McpJsonSnippets.Opts.masked()));
        assertEquals("cmd.exe", bat.path("mcpServers").path("mc-ai-mcp").path("command").asText());
        String codex = McpJsonSnippets.build("codex", URL, TOKEN, McpJsonSnippets.Opts.real());
        assertTrue(codex.contains("[mcp_servers.mc-ai-mcp]"));
        assertTrue(codex.contains(TOKEN));
    }

    @Test
    void bridgeFileFlavorUsesInstalledBridgeAndTokenFile() throws Exception {
        String bridge = "C:\\plugins\\mc-ai-mcp\\bridge\\mcp-bridge.mjs";
        String tokenFile = "C:\\plugins\\mc-ai-mcp\\mcp-token.txt";
        String raw = McpJsonSnippets.build("bridge-file", URL, TOKEN,
            McpJsonSnippets.Opts.real(), bridge, tokenFile);
        assertFalse(raw.contains("%LOCALAPPDATA%"));
        assertFalse(raw.contains(TOKEN));
        var entry = MAPPER.readTree(raw).path("mcpServers").path("mc-ai-mcp");
        assertEquals("node", entry.path("command").asText());
        var args = entry.path("args");
        assertEquals(5, args.size());
        assertEquals(bridge, args.get(0).asText());
        assertEquals("--url", args.get(1).asText());
        assertEquals(URL, args.get(2).asText());
        assertEquals("--token-file", args.get(3).asText());
        assertEquals(tokenFile, args.get(4).asText());
        for (var arg : args) {
            assertFalse("--token".equals(arg.asText()), "inline --token flag must not appear");
        }
        var masked = MAPPER.readTree(McpJsonSnippets.build("bridge-file", URL, TOKEN,
            McpJsonSnippets.Opts.masked(), bridge, tokenFile));
        assertEquals(tokenFile, masked.path("mcpServers").path("mc-ai-mcp").path("args").get(4).asText());
    }

    @Test
    void flavorsListStable() {
        assertTrue(McpJsonSnippets.flavors().contains("claude"));
        assertTrue(McpJsonSnippets.flavors().contains("stdio-env"));
        assertTrue(McpJsonSnippets.localUrlCandidates(8877).stream().anyMatch(u -> u.contains("8877")));
    }
}
