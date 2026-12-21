package rupp.co.weather.features.ai.client;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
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

    private String callSpringAiGemini(String systemPrompt, String userPrompt, byte[] imageBytes, String mimeType) {
        ChatClient.Builder builder = chatClientBuilderProvider.getIfAvailable();
        if (builder == null) {
            log.warn("Spring AI ChatClient.Builder bean is not available — falling back");
            return null;
        }
        ChatClient chatClient = builder.build();
        return circuitBreakerRegistry.getOrCreate("gemini").execute(() -> {
            if (imageBytes != null && imageBytes.length > 0 && mimeType != null) {
                return chatClient.prompt()
                        .system(systemPrompt)
                        .user(u -> u.text(userPrompt)
                                .media(MimeTypeUtils.parseMimeType(mimeType), new ByteArrayResource(imageBytes)))
                        .call()
                        .content();
            }
            return chatClient.prompt()
                    .system(systemPrompt)
                    .user(userPrompt)
                    .call()
                    .content();
        });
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
