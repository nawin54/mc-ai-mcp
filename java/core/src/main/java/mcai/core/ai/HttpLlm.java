package mcai.core.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * OpenAI-compatible chat client for direct-AI mode. The API key is sent as a
 * Bearer header and is never logged or embedded in exception messages.
 */
public final class HttpLlm implements Llm {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String endpoint;
    private final String apiKey;
    private final String model;
    private final EffortMap.Params params;
    private final Duration timeout;
    private final HttpClient http = HttpClient.newHttpClient();

    public HttpLlm(String baseUrl, String apiKey, String model, EffortMap.Effort effort) {
        this(baseUrl, apiKey, model, EffortMap.of(effort), Duration.ofSeconds(60));
    }

    HttpLlm(String baseUrl, String apiKey, String model, EffortMap.Params params, Duration timeout) {
        String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.endpoint = base + "/chat/completions";
        this.apiKey = apiKey;
        this.model = model;
        this.params = params;
        this.timeout = timeout;
    }

    @Override
    public String complete(String systemPrompt, String userPrompt) throws Exception {
        try {
            return post(true, systemPrompt, userPrompt);
        } catch (ProviderRejected e) {
            if (params.reasoningEffort() == null) throw e;
            // Some providers reject unknown fields; retry once without reasoning_effort.
            return post(false, systemPrompt, userPrompt);
        }
    }

    private String post(boolean withEffort, String systemPrompt, String userPrompt) throws Exception {
        ObjectNode body = MAPPER.createObjectNode();
        body.put("model", model);
        body.put("temperature", 0);
        body.put("max_tokens", params.maxOutputTokens());
        if (withEffort && params.reasoningEffort() != null) body.put("reasoning_effort", params.reasoningEffort());
        ArrayNode messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", systemPrompt);
        messages.addObject().put("role", "user").put("content", userPrompt);

        HttpRequest req = HttpRequest.newBuilder(URI.create(endpoint))
            .timeout(timeout)
            .header("content-type", "application/json")
            .header("authorization", "Bearer " + apiKey)
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() == 400) throw new ProviderRejected();
        if (res.statusCode() < 200 || res.statusCode() >= 300) {
            throw new IllegalStateException("llm_http_" + res.statusCode());
        }
        JsonNode parsed = MAPPER.readTree(res.body());
        JsonNode content = parsed.path("choices").path(0).path("message").path("content");
        if (!content.isTextual() || content.asText().isBlank()) {
            throw new IllegalStateException("llm_empty_content");
        }
        return content.asText();
    }

    private static final class ProviderRejected extends Exception {}
}
