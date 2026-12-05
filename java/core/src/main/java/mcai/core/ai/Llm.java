package mcai.core.ai;

/** Minimal LLM abstraction so PlanService is testable without network. */
public interface Llm {
    String complete(String systemPrompt, String userPrompt) throws Exception;
}
