package mcai.core.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class HttpLlmTest {
    @Test
    void sendsBearerAndRetriesWithoutEffortOn400() throws Exception {
        AtomicReference<String> auth = new AtomicReference<>("");
        AtomicBoolean first = new AtomicBoolean(true);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", ex -> {
            auth.set(ex.getRequestHeaders().getFirst("Authorization"));
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            int code;
            String reply;
            if (body.contains("reasoning_effort") && first.getAndSet(false)) {
                code = 400;
                reply = "{\"error\":\"unknown field reasoning_effort\"}";
            } else {
                code = 200;
                reply = "{\"choices\":[{\"message\":{\"content\":\"{\\\"ops\\\":[]}\"}}]}";
            }
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(code, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        server.start();
        try {
            HttpLlm llm = new HttpLlm("http://127.0.0.1:" + server.getAddress().getPort(), "sk-test", "model-x",
                EffortMap.Effort.HIGH);
            String out = llm.complete("sys", "user");
            assertTrue(out.contains("ops"));
            assertTrue(auth.get().startsWith("Bearer sk-test"));
            assertFalse(first.get(), "retry path should have been used");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void httpErrorsMapToCodesWithoutSecrets() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", ex -> {
            byte[] body = "denied".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(500, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        try {
            HttpLlm llm = new HttpLlm("http://127.0.0.1:" + server.getAddress().getPort(), "sk-secret", "m",
                EffortMap.Effort.OFF);
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> llm.complete("s", "u"));
            assertEquals("llm_http_500", e.getMessage());
            assertFalse(String.valueOf(e.getMessage()).contains("sk-secret"));
        } finally {
            server.stop(0);
        }
    }
}
