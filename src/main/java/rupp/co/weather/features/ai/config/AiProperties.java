package rupp.co.weather.features.ai.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "app.ai")
public class AiProperties {
    private boolean enabled = false;
    private String provider = "gemini"; // gemini (Spring AI ChatClient) | openai_compatible
    private String baseUrl = "https://generativelanguage.googleapis.com";
    private String apiKey = "";
    private String model = "gemini-3.5-flash-lite";
    private String embeddingModel = "nomic-embed-text";
    private int ragTopK = 4;
    private double ragSimilarityThreshold = 0.55;
    private int syncConcurrency = 4;

    public boolean isOpenAiCompatible() {
        return "openai_compatible".equalsIgnoreCase(provider);
    }

    public boolean isConfigured() {
        if (!enabled) {
            return false;
        }
        if (isOpenAiCompatible()) {
            return baseUrl != null && !baseUrl.isBlank();
        }
        return apiKey != null && !apiKey.isBlank() && !"disabled-local-key".equals(apiKey.trim());
    }
}
