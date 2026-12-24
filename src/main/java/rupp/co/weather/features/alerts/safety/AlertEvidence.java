package rupp.co.weather.features.alerts.safety;

import lombok.Builder;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * Everything an alert is allowed to say. A value that is not in here must not appear in a message.
 *
 * @param integration   circuit breaker name of the upstream integration
 * @param primary       the measurement that triggered the alert
 * @param supporting    further measurements, each keeping its own unit
 * @param observedAt    provider observation time; null for models, which never have one
 * @param issuedAt      forecast issuance time; null when the provider does not publish it
 * @param simulated     true for drill or demonstration values, which are always rejected
 */
@Builder(toBuilder = true)
public record AlertEvidence(
        String provider,
        String integration,
        Kind kind,
        Scope scope,
        String locationCode,
        String locationNameEn,
        String locationNameKh,
        String metric,
        Reading primary,
        List<Reading> supporting,
        OffsetDateTime observedAt,
        OffsetDateTime issuedAt,
        OffsetDateTime validFrom,
        OffsetDateTime validTo,
        OffsetDateTime retrievedAt,
        OffsetDateTime expiresAt,
        AlertSeverity severity,
        Verification verification,
        Corroboration corroboration,
        String ruleVersion,
        boolean simulated
) {
    public enum Kind { PROVIDER_REPORTED, MODEL_ESTIMATE, FORECAST, OFFICIAL_WARNING }

    public enum Scope { PROVINCE, MODEL_GRID, MARINE_GRID, RIVER_SEGMENT, OFFICIAL_AREA }

    public enum Verification { VERIFIED, UNVERIFIED }

    /** SINGLE_SOURCE is honest about most alerts: one provider says so and nothing independent confirms it. */
    public enum Corroboration { SINGLE_SOURCE, CORROBORATED, OFFICIAL }

    /**
     * One number with its own unit.
     *
     * @param periodMinutes accumulation, averaging or maximum period; 0 for an instantaneous value, null if unknown
     */
    public record Reading(String metric, Double value, String unit, Integer periodMinutes) {
    }

    public List<Reading> supporting() {
        return supporting == null ? List.of() : supporting;
    }

    public Reading reading(String wanted) {
        if (primary != null && wanted.equals(primary.metric())) return primary;
        return supporting().stream().filter(r -> wanted.equals(r.metric())).findFirst().orElse(null);
    }

    /** The moment the evidence describes, used to order competing evaluations. */
    public OffsetDateTime referenceTime() {
        if (kind == null) return null;
        return switch (kind) {
            case PROVIDER_REPORTED -> observedAt;
            case MODEL_ESTIMATE -> validTo;
            case FORECAST -> retrievedAt;
            case OFFICIAL_WARNING -> issuedAt;
        };
    }
}
