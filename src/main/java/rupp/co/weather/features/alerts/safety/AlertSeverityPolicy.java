package rupp.co.weather.features.alerts.safety;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Reading;

/**
 * Classifies a validated reading. EXTREME is not reachable here on purpose: one model or one regional
 * reading cannot establish an exceptional hazard. Only an official warning can carry it.
 */
@Component
@RequiredArgsConstructor
public class AlertSeverityPolicy {

    private final AlertSafetyProperties properties;

    public enum Decision { TRIGGERED, BELOW_THRESHOLD, UNSUPPORTED }

    public record Classification(Decision decision, AlertSeverity severity, double threshold) {
        static final Classification BELOW = new Classification(Decision.BELOW_THRESHOLD, null, 0);
        static final Classification UNSUPPORTED = new Classification(Decision.UNSUPPORTED, null, 0);
    }

    public Classification classify(Reading r) {
        return switch (r.metric()) {
            case "PRECIP_MM" -> tier(r.value(), properties.getRainModerateMmPerHour(), properties.getRainHighMmPerHour());
            case "GUST_KPH" -> tier(r.value(), properties.getGustModerateKph(), properties.getGustHighKph());
            case "TEMP_C" -> tier(r.value(), properties.getTemperatureModerateC(), properties.getTemperatureHighC());
            case "WAVE_HEIGHT_M" -> tier(r.value(), properties.getWaveModerateM(), properties.getWaveHighM());
            // The WHO category is reported separately. It never becomes an emergency severity.
            case "UV" -> r.value() >= properties.getUvAdvisoryIndex()
                    ? new Classification(Decision.TRIGGERED, AlertSeverity.ADVISORY, properties.getUvAdvisoryIndex())
                    : Classification.BELOW;
            // PM2.5 health categories are defined for 24-hour means; an instantaneous model value has none.
            default -> Classification.UNSUPPORTED;
        };
    }

    private static Classification tier(double value, double moderate, double high) {
        if (value >= high) return new Classification(Decision.TRIGGERED, AlertSeverity.HIGH, high);
        if (value >= moderate) return new Classification(Decision.TRIGGERED, AlertSeverity.MODERATE, moderate);
        return Classification.BELOW;
    }

    /** WHO Global Solar UV Index (2002) exposure categories, applied to the index rounded to a whole number. */
    public enum UvCategory {
        LOW("Low", "ទាប"), MODERATE("Moderate", "មធ្យម"), HIGH("High", "ខ្ពស់"),
        VERY_HIGH("Very High", "ខ្ពស់ណាស់"), EXTREME("Extreme", "ខ្លាំងបំផុត");

        public final String en;
        public final String kh;

        UvCategory(String en, String kh) {
            this.en = en;
            this.kh = kh;
        }

        public static UvCategory of(double uv) {
            long index = Math.round(uv);
            if (index >= 11) return EXTREME;
            if (index >= 8) return VERY_HIGH;
            if (index >= 6) return HIGH;
            if (index >= 3) return MODERATE;
            return LOW;
        }
    }
}
