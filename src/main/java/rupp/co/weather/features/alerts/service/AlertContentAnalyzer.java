package rupp.co.weather.features.alerts.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import rupp.co.weather.features.ai.client.GeminiClient;
import rupp.co.weather.features.alerts.safety.AlertAiGuardrail;
import rupp.co.weather.features.alerts.safety.AlertEvidence;
import rupp.co.weather.features.alerts.safety.AlertMessageRenderer;
import rupp.co.weather.features.alerts.safety.AlertMessageRenderer.Content;
import rupp.co.weather.features.alerts.safety.AlertMessageRenderer.CropName;
import rupp.co.weather.features.alerts.safety.AlertSafetyProperties;
import rupp.co.weather.features.alerts.safety.AlertType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Deterministic text for every alert. AI may only reword the impact and advice of a paid farmer's own advisory,
 * and only when {@link AlertAiGuardrail} accepts all six fields; otherwise the deterministic text is used.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AlertContentAnalyzer {

    private static final String SYSTEM_PROMPT = """
            You reword farm-weather notes for Cambodian farmers. The facts are fixed: you may not add any.
            Return ONLY a JSON object with exactly these string keys:
            happeningKh, happeningEn, impactKh, impactEn, solutionKh, solutionEn.
            Rules:
            - Copy the location name, every number and every unit exactly as given. Use no other number, date or place.
            - Say "forecast" or "model estimate", never "measured" or "observed".
            - Do not name a severity, an authority, an official warning, evacuation, flood or storm.
            - Do not name any product, chemical, fertiliser, dose or treatment.
            - Khmer and English must say the same thing. Each field is one or two short sentences.
            """;

    private final GeminiClient geminiClient;
    private final ObjectMapper objectMapper;
    private final AlertMessageRenderer renderer;
    private final AlertAiGuardrail guardrail;
    private final AlertSafetyProperties properties;

    public record AnalyzedAlert(Content content, boolean aiAnalyzed) {
    }

    public AnalyzedAlert analyze(AlertEvidence evidence, AlertType type, Double threshold, CropName crop, boolean paidRecipient) {
        Content facts = renderer.content(evidence, type, threshold, crop);
        AnalyzedAlert deterministic = new AnalyzedAlert(facts, false);
        if (!paidRecipient || type != AlertType.PERSONAL_ADVISORY || !properties.isAiContentEnabled()
                || geminiClient == null || !geminiClient.isConfigured()) return deterministic;
        try {
            Content ai = parse(geminiClient.generateAnswer(SYSTEM_PROMPT, objectMapper.writeValueAsString(facts)));
            var rejected = guardrail.reject(ai, facts, evidence);
            if (rejected.isPresent()) {
                log.warn("alert_ai_rejected location={} metric={} reason={}", evidence.locationCode(), evidence.metric(), rejected.get());
                return deterministic;
            }
            return new AnalyzedAlert(new Content(facts.happeningKh(), facts.happeningEn(),
                    ai.impactKh(), ai.impactEn(), ai.solutionKh(), ai.solutionEn()), true);
        } catch (RuntimeException unavailable) {
            log.warn("alert_ai_unavailable location={} metric={} error={}", evidence.locationCode(), evidence.metric(),
                    unavailable.getClass().getSimpleName());
            return deterministic;
        }
    }

    private Content parse(String raw) {
        if (raw == null) return null;
        String text = raw.trim();
        if (text.startsWith("```")) {
            int start = text.indexOf('\n');
            int end = text.lastIndexOf("```");
            if (start < 0 || end <= start) return null;
            text = text.substring(start + 1, end);
        }
        JsonNode node = objectMapper.readTree(text);
        return new Content(field(node, "happeningKh"), field(node, "happeningEn"), field(node, "impactKh"),
                field(node, "impactEn"), field(node, "solutionKh"), field(node, "solutionEn"));
    }

    private static String field(JsonNode node, String name) {
        return node.path(name).isString() ? node.path(name).asString().trim() : null;
    }
}
