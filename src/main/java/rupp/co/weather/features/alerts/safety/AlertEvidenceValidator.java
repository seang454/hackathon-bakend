package rupp.co.weather.features.alerts.safety;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Kind;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Reading;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Scope;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Verification;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;

import static rupp.co.weather.features.alerts.safety.AlertSuppressionReason.*;

/** Runs both when a condition is evaluated and again immediately before every external send. */
@Component
@RequiredArgsConstructor
public class AlertEvidenceValidator {

    /** Any period is accepted, including "not stated": the message then says the provider did not state it. */
    private static final int OPTIONAL = -1;

    /** Required unit, physically possible range and required period (null means any, but it must be known). */
    private record Contract(String unit, double min, double max, Integer periodMinutes) {
    }

    private static final Map<String, Contract> CONTRACTS = Map.ofEntries(
            Map.entry("TEMP_C", new Contract("°C", -10, 60, 0)),
            Map.entry("TEMP_MIN_C", new Contract("°C", -10, 60, 1440)),
            Map.entry("TEMP_MAX_C", new Contract("°C", -10, 60, 1440)),
            Map.entry("PRECIP_MM", new Contract("mm", 0, 400, 60)),
            Map.entry("RAIN_DAILY_MM", new Contract("mm", 0, 2000, 1440)),
            Map.entry("WIND_KPH", new Contract("km/h", 0, 350, OPTIONAL)),
            Map.entry("GUST_KPH", new Contract("km/h", 0, 420, OPTIONAL)),
            Map.entry("UV", new Contract("UV Index", 0, 25, OPTIONAL)),
            Map.entry("PM25", new Contract("µg/m³", 0, 2000, null)),
            Map.entry("WAVE_HEIGHT_M", new Contract("m", 0, 30, 1440)),
            Map.entry("DISCHARGE_M3S", new Contract("m³/s", 0, 400_000, 1440)),
            Map.entry("HUMIDITY_PCT", new Contract("%", 0, 100, null)),
            Map.entry("RAIN_PROBABILITY_PCT", new Contract("%", 0, 100, null)),
            Map.entry("ET0_MM_DAY", new Contract("mm/day", 0, 25, 1440)),
            Map.entry("SOIL_MOISTURE", new Contract("m³/m³", 0, 1, 0))
    );

    private final AlertSafetyProperties properties;

    AlertSafetyProperties properties() {
        return properties;
    }

    public Optional<AlertSuppressionReason> validate(AlertEvidence e, OffsetDateTime now) {
        if (e == null || e.kind() == null || blank(e.provider()) || blank(e.metric())) return Optional.of(MISSING_EVIDENCE);
        if (e.simulated()) return Optional.of(SIMULATED_DATA);
        if (e.verification() != Verification.VERIFIED) return Optional.of(UNVERIFIED_EVIDENCE);
        AlertSuppressionReason problem = location(e);
        if (problem == null && e.kind() != Kind.OFFICIAL_WARNING) problem = reading(e.primary());
        if (problem == null) {
            for (Reading r : e.supporting()) {
                problem = reading(r);
                if (problem != null) break;
            }
        }
        if (problem == null) problem = time(e, now);
        return Optional.ofNullable(problem);
    }

    /** Whether a user may set a reminder at this value. */
    public static boolean possible(String metric, double value) {
        Contract c = CONTRACTS.get(metric);
        return c != null && Double.isFinite(value) && value >= c.min() && value <= c.max();
    }

    private AlertSuppressionReason location(AlertEvidence e) {
        String code = e.locationCode();
        if (code == null || !code.matches("\\d{2}|\\d{4}|\\d{6}|\\d{8}")
                || !AlertLocationResolver.isRealName(e.locationNameEn())
                || !AlertLocationResolver.isRealName(e.locationNameKh())) return INVALID_LOCATION;
        if (e.scope() == null) return SCOPE_MISMATCH;
        boolean provinceCode = code.length() == 2;
        return switch (e.scope()) {
            // A province reading is not a commune measurement, and one grid cell is not a whole province.
            case PROVINCE -> provinceCode ? null : SCOPE_MISMATCH;
            case MODEL_GRID, MARINE_GRID, RIVER_SEGMENT -> provinceCode ? SCOPE_MISMATCH : null;
            case OFFICIAL_AREA -> e.kind() == Kind.OFFICIAL_WARNING ? null : SCOPE_MISMATCH;
        };
    }

    private AlertSuppressionReason reading(Reading r) {
        if (r == null || r.value() == null) return MISSING_MEASUREMENT;
        if (!Double.isFinite(r.value())) return NON_FINITE_VALUE;
        Contract c = r.metric() == null ? null : CONTRACTS.get(r.metric());
        if (c == null || !c.unit().equals(r.unit())) return INVALID_UNIT;
        if (r.value() < c.min() || r.value() > c.max()) return PHYSICALLY_INVALID;
        if (c.periodMinutes() != null && c.periodMinutes() == OPTIONAL) return null;
        if (r.periodMinutes() == null || r.periodMinutes() < 0) return UNKNOWN_ACCUMULATION_PERIOD;
        if (c.periodMinutes() != null && !c.periodMinutes().equals(r.periodMinutes())) return INCOMPATIBLE_PERIOD;
        return null;
    }

    private AlertSuppressionReason time(AlertEvidence e, OffsetDateTime now) {
        OffsetDateTime latest = now.plus(properties.getClockSkew());
        OffsetDateTime reference = e.referenceTime();
        if (e.retrievedAt() == null || reference == null) return MISSING_TIMESTAMP;
        if (reference.isAfter(latest) || e.retrievedAt().isAfter(latest)) return FUTURE_TIMESTAMP;
        if (e.kind() != Kind.PROVIDER_REPORTED) {
            if (e.validFrom() == null || e.validTo() == null) return MISSING_TIMESTAMP;
            if (e.validTo().isBefore(e.validFrom())) return INVALID_VALIDITY;
        }
        // The stored expiry can only shorten the limit, never extend it.
        OffsetDateTime expiry = expiryOf(e);
        if (e.expiresAt() == null) return MISSING_TIMESTAMP;
        if (!e.expiresAt().isAfter(now) || !expiry.isAfter(now)) return STALE_EVIDENCE;
        return null;
    }

    public OffsetDateTime expiryOf(AlertEvidence e) {
        OffsetDateTime reference = e.referenceTime();
        if (reference == null || e.retrievedAt() == null) return null;
        OffsetDateTime byRetrieval = e.retrievedAt().plus(properties.getRetrievalMaxAge());
        return switch (e.kind()) {
            case PROVIDER_REPORTED -> earlier(byRetrieval, reference.plus(properties.getObservationMaxAge()));
            case MODEL_ESTIMATE -> earlier(byRetrieval, reference.plus(properties.getModelEstimateMaxAge()));
            case FORECAST -> e.validTo() == null ? byRetrieval : earlier(byRetrieval, e.validTo());
            case OFFICIAL_WARNING -> e.validTo();
        };
    }

    public AlertEvidence withExpiry(AlertEvidence e) {
        return e.toBuilder().expiresAt(expiryOf(e)).build();
    }

    private static OffsetDateTime earlier(OffsetDateTime a, OffsetDateTime b) {
        return a.isBefore(b) ? a : b;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
