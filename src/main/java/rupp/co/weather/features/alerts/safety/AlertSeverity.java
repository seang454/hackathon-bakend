package rupp.co.weather.features.alerts.safety;

import java.util.Locale;

/** The only severity vocabulary used for alerts. Ordered from least to most severe. */
public enum AlertSeverity {
    INFO("Information", "ព័ត៌មាន"),
    ADVISORY("Advisory", "ការណែនាំ"),
    MODERATE("Moderate", "មធ្យម"),
    HIGH("High", "ខ្ពស់"),
    EXTREME("Extreme", "ខ្លាំងបំផុត");

    private final String en;
    private final String kh;

    AlertSeverity(String en, String kh) {
        this.en = en;
        this.kh = kh;
    }

    public String label(boolean english) {
        return english ? en : kh;
    }

    /** Unknown text is never guessed upwards: it is reported as null and the caller must suppress. */
    public static AlertSeverity parse(String raw) {
        if (raw == null) return null;
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }
}
