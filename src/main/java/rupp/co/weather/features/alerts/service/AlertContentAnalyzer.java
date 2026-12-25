package rupp.co.weather.features.alerts.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import rupp.co.weather.features.ai.client.GeminiClient;
import rupp.co.weather.features.alerts.domain.WeatherAlert;
import rupp.co.weather.features.alerts.safety.AlertAiGuardrail;
import rupp.co.weather.features.alerts.safety.AlertEvidence;
import rupp.co.weather.features.alerts.safety.AlertMessageRenderer;
import rupp.co.weather.features.alerts.safety.AlertMessageRenderer.Content;
import rupp.co.weather.features.alerts.safety.AlertMessageRenderer.CropName;
import rupp.co.weather.features.alerts.safety.AlertSafetyProperties;
import rupp.co.weather.features.alerts.safety.AlertType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.Optional;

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

    private static final String EXPLAIN_PROMPT = """
            A weather alert for people in Cambodia is already written. Add a short explanation below it, in simple words,
            for farmers and families. The facts are fixed: you may not add any.
            Return ONLY a JSON object with exactly these string keys: explanationEn, explanationKh.
            Rules:
            - Two or three short sentences in each language. Khmer and English must say the same thing.
            - Say in everyday words what this weather can mean for daily life, and one or two simple, common-sense steps.
            - Do not repeat the alert. Use no digits, no numbers in words, no dates and no place names.
            - Do not predict: never say what the weather will do later, today, tonight or tomorrow.
            - Do not say anything is safe, dangerous, extreme, severe or an emergency.
            - Do not mention floods, storms, authorities, official warnings, evacuation or shelter.
            - Do not name any medicine, chemical, fertiliser, product or dose.
            - Plain text only: no lists, links, emoji or formatting.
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

    public record Explanation(String en, String kh) {
    }

    /** Public weather alerts only. A flood text without the word "flood" would be useless, so floods get none. */
    public boolean canExplain(AlertType type, String metric) {
        return properties.isAiExplanationEnabled() && properties.getAiExplanationDailyMax() > 0
                && type == AlertType.PUBLIC_HAZARD && !"FLOOD".equals(metric)
                && geminiClient != null && geminiClient.isConfigured();
    }

    /** One request for both languages. Empty when the answer is missing or fails any check. */
    public Optional<Explanation> explain(WeatherAlert a) {
        JsonNode node = json(geminiClient.generateAnswer(EXPLAIN_PROMPT, objectMapper.writeValueAsString(Map.of(
                "happening", a.getHappeningEn(), "possibleEffect", a.getImpactEn(), "whatToDo", a.getSolutionEn(),
                "happeningKhmer", a.getHappeningKh(), "possibleEffectKhmer", a.getImpactKh(), "whatToDoKhmer", a.getSolutionKh()))));
        String en = node == null ? null : field(node, "explanationEn");
        String kh = node == null ? null : field(node, "explanationKh");
        var rejected = guardrail.rejectExplanation(en, kh, a);
        if (rejected.isPresent()) {
            log.warn("alert_explanation_rejected alert={} metric={} reason={}", a.getId(), a.getMetric(), rejected.get());
            return Optional.empty();
        }
        return Optional.of(new Explanation(en, kh));
    }

    private Content parse(String raw) {
        JsonNode node = json(raw);
        if (node == null) return null;
        return new Content(field(node, "happeningKh"), field(node, "happeningEn"), field(node, "impactKh"),
                field(node, "impactEn"), field(node, "solutionKh"), field(node, "solutionEn"));
    }

    private JsonNode json(String raw) {
        if (raw == null) return null;
        String text = raw.trim();
        if (text.startsWith("```")) {
            int start = text.indexOf('\n');
            int end = text.lastIndexOf("```");
            if (start < 0 || end <= start) return null;
            text = text.substring(start + 1, end);
        }
        return objectMapper.readTree(text);
    }

    private static String field(JsonNode node, String name) {
        return node.path(name).isString() ? node.path(name).asString().trim() : null;
    }
}
