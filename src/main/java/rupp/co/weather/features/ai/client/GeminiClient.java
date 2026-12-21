package rupp.co.weather.features.ai.client;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import rupp.co.weather.common.resilience.CircuitBreakerRegistry;
import rupp.co.weather.features.ai.config.AiProperties;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * Calls Google Gemini generateContent REST API using RestClient.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GeminiClient {

    private final RestClient externalRestClient;
    private final AiProperties properties;
    private final CircuitBreakerRegistry circuitBreakerRegistry;

    public boolean isConfigured() {
        return properties.isEnabled() && properties.getApiKey() != null && !properties.getApiKey().isBlank();
    }

    public String generateAnswer(String systemPrompt, String userPrompt) {
        String url = String.format("%s/v1beta/models/%s:generateContent",
                properties.getBaseUrl(), properties.getModel());

        Map<String, Object> body = Map.of(
                "system_instruction", Map.of(
                        "parts", List.of(Map.of("text", systemPrompt))
                ),
                "contents", List.of(Map.of(
                        "role", "user",
                        "parts", List.of(Map.of("text", userPrompt))
                ))
        );

        JsonNode response = circuitBreakerRegistry.getOrCreate("gemini").execute(() ->
                externalRestClient
                        .post()
                        .uri(url)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("x-goog-api-key", properties.getApiKey().trim())
                        .body(body)
                        .retrieve()
                        .body(JsonNode.class));

        if (response != null && response.has("candidates") && response.get("candidates").isArray()
                && !response.get("candidates").isEmpty()) {
            JsonNode parts = response.get("candidates").get(0).path("content").path("parts");
            if (parts.isArray() && !parts.isEmpty() && parts.get(0).has("text")) {
                return parts.get(0).get("text").asString();
            }
        }
        return null;
    }
}
