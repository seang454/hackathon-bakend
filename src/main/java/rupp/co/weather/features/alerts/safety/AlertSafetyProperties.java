package rupp.co.weather.features.alerts.safety;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Emergency switches, freshness limits and thresholds. Thresholds are operator defaults, not official
 * Cambodian warning levels: see ALERT_SAFETY.md for the source and validation status of each one.
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "app.alerts.safety")
public class AlertSafetyProperties {

    /** Changes whenever classification changes, and is stored with every alert. */
    public static final String RULE_VERSION = "2026.12-1";

    private boolean evaluationEnabled = true;
    /** Off stops every automated Telegram and Email alert. In-app alerts keep working. */
    private boolean deliveryEnabled = true;
    private List<String> disabledMetrics = new ArrayList<>();
    /** Off until flood baselines have been validated by a hydrologist. */
    private boolean floodEnabled = false;
    /** Off until an official warning feed exists. */
    private boolean emergencyBypassEnabled = false;
    /** AI wording for personal farm advice. The guardrail applies whenever this is on. */
    private boolean aiContentEnabled = false;
    /** A short AI explanation below public alerts. It never changes, delays for long, or stops the alert itself. */
    private boolean aiExplanationEnabled = false;
    /** AI requests for explanations per Cambodian day, for all users together. */
    private int aiExplanationDailyMax = 200;
    private Duration aiExplanationMaxWait = Duration.ofSeconds(45);

    private Duration observationMaxAge = Duration.ofMinutes(90);
    private Duration modelEstimateMaxAge = Duration.ofMinutes(90);
    private Duration retrievalMaxAge = Duration.ofHours(3);
    private Duration clockSkew = Duration.ofMinutes(5);

    private double rainModerateMmPerHour = 20;
    private double rainHighMmPerHour = 35;
    private double gustModerateKph = 60;
    private double gustHighKph = 80;
    private double temperatureModerateC = 38;
    private double temperatureHighC = 40;
    private double uvAdvisoryIndex = 8;
    private double waveModerateM = 1.5;
    private double waveHighM = 2.0;
    private double marineMaxCellDistanceKm = 15;

    private double sprayAdverseRainProbabilityPct = 50;
    private double sprayAdverseRainMmPerHour = 0.5;

    private int floodMinYearsOfRecord = 20;
    private double floodMaxSegmentDistanceKm = 3;

    public boolean metricEnabled(String metric) {
        if ("FLOOD".equals(metric) && !floodEnabled) return false;
        return disabledMetrics.stream().noneMatch(m -> m.trim().equalsIgnoreCase(metric));
    }
}
