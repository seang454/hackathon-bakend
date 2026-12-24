package rupp.co.weather.features.alerts.safety;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import rupp.co.weather.common.resilience.CircuitBreakerRegistry;
import rupp.co.weather.features.alerts.safety.AlertEvidence.*;
import rupp.co.weather.features.alerts.safety.AlertSeverityPolicy.Decision;
import rupp.co.weather.features.alerts.safety.OfficialWarningPolicy.OfficialWarning;
import rupp.co.weather.features.weather.domain.WeatherSnapshot;
import rupp.co.weather.features.weather.dto.MarineSafetyDto;
import rupp.co.weather.features.weather.repository.UvSnapshotRepository;
import rupp.co.weather.features.weather.repository.WeatherSnapshotRepository;
import rupp.co.weather.features.weather.service.WeatherService;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static rupp.co.weather.features.alerts.safety.AlertSuppressionReason.*;
import static rupp.co.weather.features.alerts.safety.Fixtures.*;
import static rupp.co.weather.features.weather.service.ForecastQuality.CAMBODIA;

/** Scenario numbers refer to the 40 cases listed in ALERT_SAFETY.md. */
class AlertEvidenceTest {
    private final AlertSafetyProperties properties = new AlertSafetyProperties();
    private final AlertEvidenceValidator validator = validator(properties);
    private final AlertSeverityPolicy severity = new AlertSeverityPolicy(properties);
    private final FloodRiskEvaluator flood = new FloodRiskEvaluator(properties, validator);
    private final WeatherService weather = mock(WeatherService.class);
    private final WeatherSnapshotRepository snapshots = mock(WeatherSnapshotRepository.class);
    private final CircuitBreakerRegistry breakers = breakers();
    private final WeatherEvidenceCollector collector =
            new WeatherEvidenceCollector(weather, snapshots, mock(UvSnapshotRepository.class), breakers, validator);
    private final OffsetDateTime now = OffsetDateTime.now();

    private AlertSeverityPolicy.Classification classify(String metric) {
        return severity.classify(collector.current(TUEK_LAK, metric).evidence().primary());
    }

    // 1
    @Test void normalDryDayRaisesNothing() {
        when(weather.getForecast("120404")).thenReturn(forecast(TUEK_LAK, dryDay()));
        for (String metric : new String[]{"PRECIP_MM", "GUST_KPH", "TEMP_C", "UV"}) {
            assertEquals(Decision.BELOW_THRESHOLD, classify(metric).decision(), metric);
        }
    }

    // 2, 12
    @Test void highButStableRiverRaisesNothing() {
        var stable = flood.evaluate(TUEK_LAK, river(35_000), forecast(TUEK_LAK, dryDay()), baseline());
        assertEquals(FloodRiskEvaluator.Level.UNKNOWN, stable.level());
        assertEquals(MISSING_CORROBORATION, stable.reason());
        var ordinary = flood.evaluate(TUEK_LAK, river(12_000), forecast(TUEK_LAK, dryDay()), baseline());
        assertEquals(FloodRiskEvaluator.Level.LOW, ordinary.level());
    }

    // 3, 12
    @Test void withoutBaselineNeitherFlowNorRainMeansFlood() {
        ObjectNode wet = dryDay();
        fill(wet, "daily", "precipitation_sum", 60, 7);
        var a = flood.evaluate(TUEK_LAK, river(10_000, 90_000), forecast(TUEK_LAK, wet), null);
        assertEquals(FloodRiskEvaluator.Level.UNKNOWN, a.level());
        assertEquals(MISSING_BASELINE, a.reason());
        assertNull(a.peakDischarge());
        var unvalidated = baseline();
        unvalidated.setValidatedAt(null);
        assertEquals(MISSING_BASELINE, flood.evaluate(TUEK_LAK, river(10_000, 90_000), forecast(TUEK_LAK, wet), unvalidated).reason());
    }

    // 4
    @Test void risingRiverWithoutLocalRainIsNotCorroborated() {
        assertEquals(MISSING_CORROBORATION,
                flood.evaluate(TUEK_LAK, river(20_000, 50_000), forecast(TUEK_LAK, dryDay()), baseline()).reason());
    }

    // 5, 6
    @Test void corroboratedFloodKeepsItsSeverityAndNeverBecomesExtreme() {
        ObjectNode wet = dryDay();
        fill(wet, "daily", "precipitation_sum", 20, 7);
        var moderate = flood.evaluate(TUEK_LAK, river(20_000, 35_000), forecast(TUEK_LAK, wet), baseline());
        assertEquals(AlertSeverity.MODERATE, moderate.evidence().severity());
        var high = flood.evaluate(TUEK_LAK, river(20_000, 300_000), forecast(TUEK_LAK, wet), baseline());
        assertEquals(AlertSeverity.HIGH, high.evidence().severity());
        assertEquals(Corroboration.CORROBORATED, high.evidence().corroboration());
    }

    @Test void riverCellAwayFromTheValidatedSegmentIsRejected() {
        ObjectNode elsewhere = river(20_000, 50_000);
        elsewhere.put("latitude", 11.80);
        assertEquals(RIVER_SEGMENT_MISMATCH, flood.evaluate(TUEK_LAK, elsewhere, forecast(TUEK_LAK, dryDay()), baseline()).reason());
    }

    // 6
    @ParameterizedTest
    @ValueSource(strings = {"PRECIP_MM", "GUST_KPH", "TEMP_C", "WAVE_HEIGHT_M", "UV"})
    void noModelValueReachesExtreme(String metric) {
        var c = severity.classify(new Reading(metric, 10_000., "", 0));
        assertEquals(Decision.TRIGGERED, c.decision());
        assertTrue(c.severity().compareTo(AlertSeverity.EXTREME) < 0);
    }

    // 7
    @Test void freshHeavyRainIsRecognised() {
        ObjectNode wet = dryDay();
        fill(wet, "hourly", "precipitation", 38.5, 168);
        when(weather.getForecast("120404")).thenReturn(forecast(TUEK_LAK, wet));
        var e = collector.current(TUEK_LAK, "PRECIP_MM").evidence();
        assertEquals(60, e.primary().periodMinutes());
        assertEquals("mm", e.primary().unit());
        assertEquals(Kind.MODEL_ESTIMATE, e.kind());
        assertEquals(AlertSeverity.HIGH, severity.classify(e.primary()).severity());
    }

    // 8
    @Test void rainWithoutAKnownPeriodIsSuppressed() {
        when(snapshots.findTopByProvinceCodeOrderByFetchedAtDesc("12")).thenReturn(Optional.of(snapshot(LocalDateTime.now(CAMBODIA))));
        assertEquals(UNKNOWN_ACCUMULATION_PERIOD, collector.current(PHNOM_PENH, "PRECIP_MM").reason());
        assertNotNull(collector.current(PHNOM_PENH, "TEMP_C").evidence());
    }

    // 9
    @Test void sustainedWindAndGustStaySeparate() {
        ObjectNode windy = dryDay();
        fill(windy, "hourly", "wind_speed_10m", 30, 168);
        fill(windy, "hourly", "wind_gusts_10m", 72, 168);
        when(weather.getForecast("120404")).thenReturn(forecast(TUEK_LAK, windy));
        assertEquals(30, collector.current(TUEK_LAK, "WIND_KPH").evidence().primary().value());
        assertEquals(72, collector.current(TUEK_LAK, "GUST_KPH").evidence().primary().value());
        assertEquals(AlertSeverity.MODERATE, classify("GUST_KPH").severity());
        assertEquals(Decision.UNSUPPORTED, classify("WIND_KPH").decision());
    }

    // 13
    @Test void oldObservationDownloadedJustNowIsRejected() {
        var old = snapshot(LocalDateTime.now(CAMBODIA).minusHours(9));
        when(snapshots.findTopByProvinceCodeOrderByFetchedAtDesc("12")).thenReturn(Optional.of(old));
        assertEquals(STALE_EVIDENCE, collector.current(PHNOM_PENH, "TEMP_C").reason());
    }

    // 14
    @Test void provinceReadingIsNeverUsedForACommune() {
        when(snapshots.findTopByProvinceCodeOrderByFetchedAtDesc(any())).thenReturn(Optional.of(snapshot(LocalDateTime.now(CAMBODIA))));
        when(weather.getForecast("120404")).thenThrow(new IllegalStateException("down"));
        assertEquals(SOURCE_UNAVAILABLE, collector.current(TUEK_LAK, "TEMP_C").reason());
        verifyNoInteractions(snapshots);
        assertEquals(Optional.of(SCOPE_MISMATCH), validator.validate(rain(40, null, now).toBuilder().scope(Scope.PROVINCE).build(), now));
    }

    // 15
    @Test void missingTimesAreRejected() {
        var noTime = snapshot(LocalDateTime.now(CAMBODIA));
        noTime.setLastUpdated(null);
        when(snapshots.findTopByProvinceCodeOrderByFetchedAtDesc("12")).thenReturn(Optional.of(noTime));
        assertEquals(MISSING_TIMESTAMP, collector.current(PHNOM_PENH, "TEMP_C").reason());
        var e = rain(40, null, now);
        assertEquals(Optional.of(MISSING_TIMESTAMP), validator.validate(e.toBuilder().retrievedAt(null).build(), now));
        assertEquals(Optional.of(MISSING_TIMESTAMP), validator.validate(e.toBuilder().validTo(null).build(), now));
        assertEquals(Optional.of(FUTURE_TIMESTAMP), validator.validate(e.toBuilder().validTo(now.plusHours(2)).build(), now));
    }

    // 16
    @ParameterizedTest
    @ValueSource(strings = {"inch", "cm", "", "km/h"})
    void wrongUnitsAreRejected(String unit) {
        assertEquals(Optional.of(INVALID_UNIT), validator.validate(evidence("PRECIP_MM", 40, unit, 60, null, now), now));
        ObjectNode wrong = dryDay();
        ((ObjectNode) wrong.get("hourly_units")).put("precipitation", unit);
        when(weather.getForecast("120404")).thenReturn(forecast(TUEK_LAK, wrong));
        assertEquals(INVALID_UNIT, collector.current(TUEK_LAK, "PRECIP_MM").reason());
    }

    // 17
    @Test void impossibleValuesAreRejected() {
        assertEquals(Optional.of(PHYSICALLY_INVALID), validator.validate(rain(-1, null, now), now));
        assertEquals(Optional.of(PHYSICALLY_INVALID), validator.validate(rain(5000, null, now), now));
        assertEquals(Optional.of(PHYSICALLY_INVALID), validator.validate(evidence("TEMP_C", 85, "°C", 0, null, now), now));
        assertEquals(Optional.of(NON_FINITE_VALUE), validator.validate(rain(Double.NaN, null, now), now));
    }

    // 18
    @Test void openCircuitBreakerSuppressesEvenCachedData() {
        when(weather.getForecast("120404")).thenReturn(forecast(TUEK_LAK, dryDay()));
        var breaker = breakers.getOrCreate(WeatherEvidenceCollector.FORECAST_API);
        for (int i = 0; i < 20 && !collector.circuitOpen(WeatherEvidenceCollector.FORECAST_API); i++) {
            assertThrows(RuntimeException.class, () -> breaker.execute(() -> { throw new IllegalStateException("down"); }));
        }
        assertEquals(CIRCUIT_OPEN, collector.current(TUEK_LAK, "PRECIP_MM").reason());
        verify(weather, never()).getForecast(any());
    }

    // 36
    @Test void drillValuesAreAlwaysRejected() {
        assertEquals(Optional.of(SIMULATED_DATA), validator.validate(rain(60, AlertSeverity.HIGH, now).toBuilder().simulated(true).build(), now));
    }

    @Test void uvAndPm25AreNeverEmergencies() {
        assertEquals(AlertSeverity.ADVISORY, severity.classify(new Reading("UV", 13., "UV Index", 60)).severity());
        assertEquals(Decision.UNSUPPORTED, severity.classify(new Reading("PM25", 300., "µg/m³", 0)).decision());
        assertEquals("Very High", AlertSeverityPolicy.UvCategory.of(8).en);
        assertEquals("Extreme", AlertSeverityPolicy.UvCategory.of(11).en);
        assertEquals("High", AlertSeverityPolicy.UvCategory.of(7.4).en);
    }

    @Test void wavesNeedACompleteDayFromANearbySeaCell() {
        when(weather.getMarineSafety("180101")).thenReturn(marine(sea(2.2, 24)), marine(sea(2.2, 23)));
        var e = collector.coastalWave(COAST).evidence();
        assertEquals(AlertSeverity.HIGH, severity.classify(e.primary()).severity());
        assertEquals(INCOMPLETE_SERIES, collector.coastalWave(COAST).reason());
        ObjectNode far = sea(2.2, 24);
        far.put("latitude", 9.9);
        when(weather.getMarineSafety("180101")).thenReturn(marine(far));
        assertEquals(SCOPE_MISMATCH, collector.coastalWave(COAST).reason());
        ObjectNode gap = sea(2.2, 24);
        ((ArrayNode) gap.get("hourly").get("wave_height")).setNull(5);
        when(weather.getMarineSafety("180101")).thenReturn(marine(gap));
        assertEquals(INCOMPLETE_SERIES, collector.coastalWave(COAST).reason());
    }

    @Test void officialWarningDoesNotNeedLocalRainButNeedsATrustedSource() {
        var policy = new OfficialWarningPolicy();
        var ok = new OfficialWarning("MOWRAM", "test-1", "https://mowram.gov.kh/x", "12", AlertSeverity.HIGH, now.minusHours(1), now.plusHours(5));
        assertTrue(policy.check(ok, "120404", now).isEmpty());
        assertEquals(Optional.of(SCOPE_MISMATCH), policy.check(ok, "0201", now));
        assertEquals(Optional.of(STALE_EVIDENCE), policy.check(ok, "120404", now.plusHours(6)));
        for (String url : new String[]{"http://mowram.gov.kh/x", "https://mowram.gov.kh.evil.example/x", "https://notmowram.gov.kh/"}) {
            var fake = new OfficialWarning("MOWRAM", "test-1", url, "12", AlertSeverity.HIGH, now.minusHours(1), now.plusHours(5));
            assertEquals(Optional.of(UNTRUSTED_OFFICIAL_SOURCE), policy.check(fake, "120404", now));
        }
    }

    private static MarineSafetyDto marine(ObjectNode raw) {
        return new MarineSafetyDto("180101", "", "", null, null, "UNKNOWN", "", "", raw);
    }

    private static WeatherSnapshot snapshot(LocalDateTime updated) {
        return WeatherSnapshot.builder().provinceCode("12").tempC(39.).precipMm(50.).windKph(20.).gustKph(70.)
                .lastUpdated(updated.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))).fetchedAt(OffsetDateTime.now()).build();
    }
}
