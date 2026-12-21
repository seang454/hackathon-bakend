package rupp.co.weather.features.ai.client;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.MimeTypeUtils;
import org.springframework.web.client.RestClient;
import rupp.co.weather.common.resilience.CircuitBreakerRegistry;
import rupp.co.weather.features.ai.config.AiProperties;
import tools.jackson.databind.JsonNode;

import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Standard Spring AI ChatClient facade with dynamic provider switching:
 * - provider=gemini (default): uses Spring AI ChatClient backed by Google GenAI (Gemini).
 * - provider=openai_compatible: calls any OpenAI-compatible /chat/completions endpoint
 *   (Ollama, vLLM, fine-tuned Khmer agro LLM, OpenRouter, OpenAI).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GeminiClient {

    private final ObjectProvider<ChatClient.Builder> chatClientBuilderProvider;
    private final RestClient externalRestClient;
    private final AiProperties properties;
    private final CircuitBreakerRegistry circuitBreakerRegistry;

    public boolean isConfigured() {
        return properties.isConfigured();
    }

    public String generateAnswer(String systemPrompt, String userPrompt) {
        if (properties.isOpenAiCompatible()) {
            return callOpenAiCompatible(systemPrompt, userPrompt, null, null);
        }
        return callSpringAiGemini(systemPrompt, userPrompt, null, null);
    }

    public String generateAnswerWithImage(String systemPrompt, String userPrompt, byte[] imageBytes, String mimeType) {
        if (properties.isOpenAiCompatible()) {
            return callOpenAiCompatible(systemPrompt, userPrompt, imageBytes, mimeType);
        }
        return callSpringAiGemini(systemPrompt, userPrompt, imageBytes, mimeType);
    }

    /**
     * Streams tokens/chunks incrementally as Gemini generates them.
     * Calls {@code onChunk} for every non-empty text chunk and returns the full concatenated answer.
     */
    public String streamAnswer(
            String systemPrompt,
            String userPrompt,
            byte[] imageBytes,
            String mimeType,
            Consumer<String> onChunk
    ) {
        if (properties.isOpenAiCompatible()) {
            String full = callOpenAiCompatible(systemPrompt, userPrompt, imageBytes, mimeType);
            if (full != null && !full.isBlank()) {
                onChunk.accept(full);
            }
            return full;
        }
        ChatClient.Builder builder = chatClientBuilderProvider.getIfAvailable();
        if (builder == null) {
            log.warn("Spring AI ChatClient.Builder bean is not available — falling back");
            return null;
        }
        ChatClient chatClient = builder.build();
        return circuitBreakerRegistry.getOrCreate("gemini").execute(() -> {
            ChatClient.ChatClientRequestSpec spec = chatClient.prompt().system(systemPrompt);
            if (imageBytes != null && imageBytes.length > 0 && mimeType != null) {
                spec = spec.user(u -> u.text(userPrompt)
                        .media(MimeTypeUtils.parseMimeType(mimeType), new ByteArrayResource(imageBytes)));
            } else {
                spec = spec.user(userPrompt);
            }
            StringBuilder full = new StringBuilder();
            Iterable<ChatResponse> stream = spec.stream().chatResponse().toIterable();
            for (ChatResponse chunkResponse : stream) {
                String piece = extractChunkText(chunkResponse);
                if (piece != null && !piece.isEmpty()) {
                    full.append(piece);
                    onChunk.accept(piece);
                }
            }
            String result = full.toString().trim();
            return result.isEmpty() ? null : result;
        });
    }

    private String callSpringAiGemini(String systemPrompt, String userPrompt, byte[] imageBytes, String mimeType) {
        ChatClient.Builder builder = chatClientBuilderProvider.getIfAvailable();
        if (builder == null) {
            log.warn("Spring AI ChatClient.Builder bean is not available — falling back");
            return null;
        }
        ChatClient chatClient = builder.build();
        return circuitBreakerRegistry.getOrCreate("gemini").execute(() -> {
            ChatResponse response;
            if (imageBytes != null && imageBytes.length > 0 && mimeType != null) {
                response = chatClient.prompt()
                        .system(systemPrompt)
                        .user(u -> u.text(userPrompt)
                                .media(MimeTypeUtils.parseMimeType(mimeType), new ByteArrayResource(imageBytes)))
                        .call()
                        .chatResponse();
            } else {
                response = chatClient.prompt()
                        .system(systemPrompt)
                        .user(userPrompt)
                        .call()
                        .chatResponse();
            }
            return extractFullText(response);
        });
    }

    /**
     * Spring AI's GoogleGenAiChatModel maps each Gemini Content Part to its own Generation in
     * ChatResponse.getResults(). Calling .content() only returns results.get(0), which truncates
     * multi-part responses mid-sentence. Join all non-thought Generation parts here.
     */
    private String extractFullText(ChatResponse response) {
        String raw = extractChunkText(response);
        if (raw == null) {
            return null;
        }
        String full = raw.trim();
        log.debug("Gemini returned {} part(s), total {} chars",
                response.getResults() != null ? response.getResults().size() : 0, full.length());
        return full.isEmpty() ? null : full;
    }

    private String extractChunkText(ChatResponse response) {
        if (response == null || response.getResults() == null || response.getResults().isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (Generation gen : response.getResults()) {
            if (gen == null || gen.getOutput() == null) {
                continue;
            }
            Map<String, Object> meta = gen.getOutput().getMetadata();
            if (meta != null && Boolean.TRUE.equals(meta.get("isThought"))) {
                continue;
            }
            String text = gen.getOutput().getText();
            if (text != null && !text.isEmpty()) {
                sb.append(text);
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private String callOpenAiCompatible(String systemPrompt, String userPrompt, byte[] imageBytes, String mimeType) {
        String base = properties.getBaseUrl().replaceAll("/+$", "");
        String url = base.endsWith("/chat/completions") ? base : (base + "/chat/completions");

        Object userContent;
        if (imageBytes != null && imageBytes.length > 0 && mimeType != null) {
            String dataUrl = "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(imageBytes);
            userContent = List.of(
                    Map.of("type", "text", "text", userPrompt),
                    Map.of("type", "image_url", "image_url", Map.of("url", dataUrl))
            );
        } else {
            userContent = userPrompt;
        }

        Map<String, Object> body = Map.of(
                "model", properties.getModel(),
                "messages", List.of(
                        Map.of("role", "system", "content", systemPrompt),
                        Map.of("role", "user", "content", userContent)
                ),
                "temperature", 0.3
        );

        JsonNode response = circuitBreakerRegistry.getOrCreate("gemini").execute(() -> {
            RestClient.RequestBodySpec spec = externalRestClient
                    .post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON);
            if (properties.getApiKey() != null && !properties.getApiKey().isBlank()) {
                spec = spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.getApiKey().trim());
            }
            return spec.body(body).retrieve().body(JsonNode.class);
        });

        if (response != null && response.has("choices") && response.get("choices").isArray()
                && !response.get("choices").isEmpty()) {
            JsonNode content = response.get("choices").get(0).path("message").path("content");
            if (content.isString()) {
                return content.asString();
            }
        }
        return null;
    }
}
