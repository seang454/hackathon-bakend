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
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;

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
    private final ObjectMapper objectMapper;

    private static final String CUT_SHORT = "\n\n(ចម្លើយនេះមិនទាន់ចប់ទេ។ សូមសួរបន្ត។ · This answer was cut short. Ask me to continue.)";

    private final HttpClient streamingHttpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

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
            StreamControl control,
            Consumer<String> onChunk
    ) {
        if (properties.isOpenAiCompatible()) {
            String full = callOpenAiCompatible(systemPrompt, userPrompt, imageBytes, mimeType);
            if (full != null && !full.isBlank()) {
                onChunk.accept(full);
            }
            return full;
        }
        return circuitBreakerRegistry.getOrCreate("gemini").execute(() -> {
            try {
                return streamGeminiSse(systemPrompt, userPrompt, imageBytes, mimeType, control, onChunk);
            } catch (RuntimeException ex) {
                control.check();
                throw ex;
            } catch (Exception ex) {
                control.check();
                throw new IllegalStateException("Gemini SSE stream failed", ex);
            }
        });
    }

    /**
     * True token streaming via Gemini's native SSE endpoint ({@code :streamGenerateContent?alt=sse}).
     * Spring AI 2.0.0's Google GenAI stream() buffers the upstream response and emits all chunks at once,
     * so streaming reads Gemini's SSE lines directly with the JDK HttpClient and forwards each piece immediately.
     */
    private String streamGeminiSse(
            String systemPrompt,
            String userPrompt,
            byte[] imageBytes,
            String mimeType,
            StreamControl control,
            Consumer<String> onChunk
    ) throws Exception {
        String base = (properties.getBaseUrl() == null || properties.getBaseUrl().isBlank())
                ? "https://generativelanguage.googleapis.com"
                : properties.getBaseUrl().replaceAll("/+$", "");
        String url = base + "/v1beta/models/" + properties.getModel() + ":streamGenerateContent?alt=sse";

        List<Map<String, Object>> parts = new ArrayList<>();
        parts.add(Map.of("text", userPrompt));
        if (imageBytes != null && imageBytes.length > 0 && mimeType != null) {
            parts.add(Map.of("inline_data", Map.of(
                    "mime_type", mimeType,
                    "data", Base64.getEncoder().encodeToString(imageBytes))));
        }
        Map<String, Object> body = Map.of(
                "systemInstruction", Map.of("parts", List.of(Map.of("text", systemPrompt))),
                "contents", List.of(Map.of("role", "user", "parts", parts)),
                "generationConfig", Map.of("temperature", 0.3, "maxOutputTokens", 4096)
        );

        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(85))
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .header("x-goog-api-key", properties.getApiKey().trim())
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();

        HttpResponse<Stream<String>> response = streamingHttpClient.send(
                request, HttpResponse.BodyHandlers.ofLines());
        StringBuilder full = new StringBuilder();
        boolean complete = false;
        boolean cutShort = false;
        try (Stream<String> lines = response.body()) {
            control.attach(lines);
            if (response.statusCode() != 200) throw new IllegalStateException("Gemini HTTP " + response.statusCode());
            Iterator<String> it = lines.iterator();
            while (it.hasNext()) {
                control.check();
                String line = it.next();
                if (!line.startsWith("data:")) {
                    continue;
                }
                String json = line.substring(5).trim();
                if (json.isEmpty()) {
                    continue;
                }
                JsonNode node = objectMapper.readTree(json);
                if (node.has("error")) {
                    throw new IllegalStateException("Gemini stream error: " + node.path("error").path("message").asString("unknown"));
                }
                JsonNode candidateParts = node.path("candidates").path(0).path("content").path("parts");
                if (candidateParts.isArray()) {
                    for (JsonNode part : candidateParts) {
                        if (part.path("thought").asBoolean(false)) {
                            continue;
                        }
                        JsonNode text = part.path("text");
                        if (text.isString() && !text.asString().isEmpty()) {
                            full.append(text.asString());
                            onChunk.accept(text.asString());
                        }
                    }
                }
                String reason = node.path("candidates").path(0).path("finishReason").asString("");
                if (!reason.isEmpty()) {
                    if ("STOP".equals(reason) || "MAX_TOKENS".equals(reason)) {
                        complete = true;
                        cutShort = "MAX_TOKENS".equals(reason);
                    } else {
                        log.warn("Gemini stream ended with finishReason={}", reason);
                        if (!full.isEmpty()) {
                            complete = true;
                            cutShort = true;
                        } else {
                            throw new IllegalStateException("Incomplete Gemini answer: " + reason);
                        }
                    }
                }
            }
        }
        control.check();
        if (!complete && full.isEmpty()) throw new IllegalStateException("Gemini ended without a completion event");
        if (!full.isEmpty() && (cutShort || !complete)) {
            full.append(CUT_SHORT);
            onChunk.accept(CUT_SHORT);
        }
        String result = full.toString().trim();
        return result.isEmpty() ? null : result;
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
