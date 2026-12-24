package rupp.co.weather.features.alerts.safety;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Corroboration;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Kind;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Reading;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Scope;
import rupp.co.weather.features.alerts.safety.AlertLocationResolver.LocationLabel;
import rupp.co.weather.features.weather.dto.ForecastDto;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

import static rupp.co.weather.features.alerts.safety.AlertSuppressionReason.*;
import static rupp.co.weather.features.weather.service.ForecastQuality.*;

/**
 * Experimental flood inference. A discharge only means something relative to the same river in the same
 * season, so there is no universal m³/s limit here. The result never exceeds HIGH.
 */
@Component
@RequiredArgsConstructor
public class FloodRiskEvaluator {

    private final AlertSafetyProperties properties;
    private final AlertEvidenceValidator validator;

    public enum Level { UNKNOWN, LOW, MODERATE, HIGH }

    public record Assessment(Level level, AlertSuppressionReason reason, Double currentDischarge, Double peakDischarge,
                             Double rain7dMm, AlertEvidence evidence, double threshold) {
        static Assessment unknown(AlertSuppressionReason reason, Double rain) {
            return new Assessment(Level.UNKNOWN, reason, null, null, rain, null, 0);
        }
    }

    public Assessment evaluate(LocationLabel place, JsonNode river, ForecastDto weather, FloodBaseline baseline) {
        if (river == null || weather == null || weather.forecast() == null) return Assessment.unknown(SOURCE_UNAVAILABLE, null);
        if (!usable(weather)) return Assessment.unknown(STALE_EVIDENCE, null);
        JsonNode rainDaily = weather.forecast().path("daily");
        JsonNode flowDaily = river.path("daily");
        if (!dated(rainDaily, 7) || !dated(flowDaily, 7)) return Assessment.unknown(INCOMPLETE_SERIES, null);
        if (!"mm".equals(WeatherEvidenceCollector.unit(weather.forecast().path("daily_units"), "precipitation_sum"))
                || !"m³/s".equals(WeatherEvidenceCollector.unit(river.path("daily_units"), "river_discharge"))) {
            return Assessment.unknown(INVALID_UNIT, null);
        }
        double peak = 0;
        double rain = 0;
        for (int i = 0; i < 7; i++) {
            Double q = value(flowDaily.get("river_discharge"), i);
            Double mm = value(rainDaily.get("precipitation_sum"), i);
            if (q == null || mm == null) return Assessment.unknown(INCOMPLETE_SERIES, null);
            if (q < 0 || mm < 0) return Assessment.unknown(PHYSICALLY_INVALID, null);
            peak = Math.max(peak, q);
            rain += mm;
        }
        double current = value(flowDaily.get("river_discharge"), 0);
        rain = Math.round(rain * 10) / 10.0;

        // Without a baseline the modelled flow is not shown either: the 5 km cell may be on another river.
        if (!complete(baseline, place)) return Assessment.unknown(MISSING_BASELINE, rain);
        LocationLabel segment = new LocationLabel(place.code(), place.provinceCode(), place.nameEn(), place.nameKh(),
                baseline.getSegmentLat(), baseline.getSegmentLng());
        if (!WeatherEvidenceCollector.near(segment, river, properties.getFloodMaxSegmentDistanceKm())) {
            return Assessment.unknown(RIVER_SEGMENT_MISMATCH, rain);
        }

        LocalDate today = LocalDate.now(CAMBODIA);
        AlertEvidence evidence = validator.withExpiry(WeatherEvidenceCollector.base(place, "FLOOD")
                .provider("GloFAS via Open-Meteo").integration(WeatherEvidenceCollector.FLOOD_API)
                .kind(Kind.FORECAST).scope(Scope.RIVER_SEGMENT)
                .primary(new Reading("DISCHARGE_M3S", peak, "m³/s", 1440))
                .supporting(List.of())
                .validFrom(today.atStartOfDay(CAMBODIA).toOffsetDateTime())
                .validTo(today.plusDays(7).atStartOfDay(CAMBODIA).toOffsetDateTime())
                .retrievedAt(WeatherEvidenceCollector.retrievedAt(river))
                .corroboration(Corroboration.CORROBORATED).build());
        var invalid = validator.validate(evidence, OffsetDateTime.now());
        if (invalid.isPresent()) return Assessment.unknown(invalid.get(), rain);

        if (peak < baseline.getDischargeP90M3s()) {
            return new Assessment(Level.LOW, null, current, peak, rain, evidence, baseline.getDischargeP90M3s());
        }
        boolean rising = peak >= current * (1 + baseline.getMinRelativeIncrease());
        if (!rising || rain < baseline.getCorroboratingRain7dMm()) {
            return new Assessment(Level.UNKNOWN, MISSING_CORROBORATION, current, peak, rain, null, 0);
        }
        boolean high = peak >= baseline.getDischargeP99M3s();
        return new Assessment(high ? Level.HIGH : Level.MODERATE, null, current, peak, rain,
                evidence.toBuilder().severity(high ? AlertSeverity.HIGH : AlertSeverity.MODERATE).build(),
                high ? baseline.getDischargeP99M3s() : baseline.getDischargeP90M3s());
    }

    private boolean complete(FloodBaseline b, LocationLabel place) {
        return b != null && b.getValidatedAt() != null && place.code().equals(b.getLocationCode())
                && b.getCalendarMonth() != null && b.getCalendarMonth() == LocalDate.now(CAMBODIA).getMonthValue()
                && b.getYearsOfRecord() != null && b.getYearsOfRecord() >= properties.getFloodMinYearsOfRecord()
                && positive(b.getDischargeP90M3s()) && positive(b.getDischargeP99M3s())
                && b.getDischargeP99M3s() > b.getDischargeP90M3s()
                && positive(b.getMinRelativeIncrease()) && positive(b.getCorroboratingRain7dMm())
                && b.getSegmentLat() != null && b.getSegmentLng() != null;
    }

    private static boolean positive(Double n) {
        return n != null && Double.isFinite(n) && n > 0;
    }
}
