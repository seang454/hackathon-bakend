package rupp.co.weather.features.alerts.safety;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import rupp.co.weather.features.agriculture.repository.CropProfileRepository;
import rupp.co.weather.features.agriculture.service.AgricultureAdvisoryService;
import rupp.co.weather.features.alerts.safety.HazardSignal.State;
import rupp.co.weather.features.weather.repository.UvSnapshotRepository;
import rupp.co.weather.features.weather.repository.WeatherSnapshotRepository;
import rupp.co.weather.features.weather.service.WeatherService;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static rupp.co.weather.features.alerts.safety.Fixtures.*;
import static rupp.co.weather.features.weather.service.ForecastQuality.CAMBODIA;

class AgricultureAlertEvaluatorTest {
    private static final LocalDate DAY = LocalDate.of(2026, 6, 10);
    private final WeatherService weather = mock(WeatherService.class);
    private final CropProfileRepository crops = mock(CropProfileRepository.class);
    private final AlertSafetyProperties properties = new AlertSafetyProperties();
    private final AgricultureAlertEvaluator evaluator = new AgricultureAlertEvaluator(weather, new AgricultureAdvisoryService(crops, weather), crops,
            new WeatherEvidenceCollector(weather, mock(WeatherSnapshotRepository.class), mock(UvSnapshotRepository.class), breakers(), validator(properties)), properties);
    private final ObjectNode day = dryDay();

    @BeforeEach void setUp() {
        when(crops.findById("RICE_WET")).thenReturn(Optional.of(RICE));
        when(crops.findById("CASSAVA")).thenReturn(Optional.of(CASSAVA));
        when(weather.getForecast("120404")).thenReturn(forecast(TUEK_LAK, day));
    }

    @Test void unknownOrMissingCropGetsNoProfile() {
        assertTrue(evaluator.crop(null).isEmpty());
        assertTrue(evaluator.crop(" ").isEmpty());
        assertTrue(evaluator.crop("DURIAN").isEmpty());
        assertEquals("CASSAVA", evaluator.crop("cassava").orElseThrow().getCode());
    }

    // 11
    @Test void missingEt0NeverBecomesADefault() {
        ((ObjectNode) day.get("daily")).remove("et0_fao_evapotranspiration");
        fill(day, "hourly", "soil_moisture_3_to_9cm", .05, 168);
        assertEquals(State.UNKNOWN, evaluator.irrigation(TUEK_LAK, RICE).state());
    }

    // 33
    @Test void sameWeatherGivesEachCropItsOwnAnswer() {
        fill(day, "hourly", "soil_moisture_3_to_9cm", .22, 168);
        var vegetables = rupp.co.weather.features.agriculture.domain.CropProfile.builder().code("VEGETABLES").nameEn("Leafy Vegetables").nameKh("បន្លែស្លឹក")
                .minTempC(18).maxTempC(33).maxSprayWindKph(10).dailyWaterNeedMm(5).minSoilMoisture(.24).build();
        when(crops.findById("VEGETABLES")).thenReturn(Optional.of(vegetables));
        assertEquals(State.TRIGGERED, evaluator.irrigation(TUEK_LAK, vegetables).state());
        assertEquals(State.CLEAR, evaluator.irrigation(TUEK_LAK, CASSAVA).state());
    }

    /** The model sees open soil, not the water in a paddy: neither "needs water" nor "enough water". */
    @Test void aRiceFieldGetsNoWaterAlertInEitherDirection() {
        for (double moisture : new double[]{.05, .22, .45}) {
            fill(day, "hourly", "soil_moisture_3_to_9cm", moisture, 168);
            assertEquals(State.UNKNOWN, evaluator.irrigation(TUEK_LAK, RICE).state());
        }
    }

    // 34
    @Test void sprayingWarningIsReachableAndKeepsUnitsApart() {
        assertEquals(State.CLEAR, evaluator.spraying(TUEK_LAK, RICE).state());
        fill(day, "hourly", "precipitation_probability", 80, 168);
        var wet = evaluator.spraying(TUEK_LAK, RICE);
        assertEquals(State.TRIGGERED, wet.state());
        assertEquals("%", wet.evidence().primary().unit());
        assertEquals(80, wet.evidence().primary().value());
        assertEquals("km/h", wet.evidence().reading("WIND_KPH").unit());
        fill(day, "hourly", "precipitation_probability", 5, 168);
        fill(day, "hourly", "wind_speed_10m", 28, 168);
        assertEquals("km/h", evaluator.spraying(TUEK_LAK, RICE).evidence().primary().unit());
    }

    @Test void missingSprayDataIsNotDanger() {
        ((ArrayNode) day.get("hourly").get("wind_gusts_10m")).removeAll();
        assertEquals(State.UNKNOWN, evaluator.spraying(TUEK_LAK, RICE).state());
    }

    // 35: the clock is fixed, so the answer never depends on when the tests run.
    @ParameterizedTest
    @CsvSource({"00:30, TRIGGERED", "12:00, TRIGGERED", "15:59, TRIGGERED", "17:00, UNKNOWN"})
    void dryingUsesTodayAndExpiresAfterDryingHours(LocalTime time, State expected) {
        at(time, () -> {
            ObjectNode wet = wetDay();
            var today = evaluator.drying(TUEK_LAK, RICE);
            assertEquals(expected, today.state());
            if (expected == State.TRIGGERED) {
                assertEquals(DAY, today.evidence().validFrom().atZoneSameInstant(CAMBODIA).toLocalDate());
            }
            // Without a value for today, tomorrow's value must not be used instead.
            ((ArrayNode) wet.get("daily").get("precipitation_probability_max")).setNull(0);
            assertEquals(State.UNKNOWN, evaluator.drying(TUEK_LAK, RICE).state());
        });
    }

    private ObjectNode wetDay() {
        ObjectNode wet = dryDay();
        fill(wet, "daily", "precipitation_probability_max", 90, 7);
        fill(wet, "daily", "precipitation_sum", 12, 7);
        fill(wet, "hourly", "precipitation_probability", 90, 168);
        var forecast = forecast(TUEK_LAK, wet);
        when(weather.getForecast("120404")).thenReturn(forecast);
        return wet;
    }

    /** Runs the body as if it were this Cambodia time. Every java.time "now" call reads one of these clocks. */
    private static void at(LocalTime time, Runnable body) {
        Clock fixed = Clock.fixed(DAY.atTime(time).atZone(CAMBODIA).toInstant(), CAMBODIA);
        try (var clock = mockStatic(Clock.class, call -> call.getMethod().getName().startsWith("system") ? fixed : call.callRealMethod())) {
            assertEquals(DAY, LocalDate.now(CAMBODIA));
            assertEquals(time, OffsetDateTime.now().toLocalTime());
            body.run();
        }
    }

    // 10
    @Test void briefingNeedsEveryValueAndHasNoDefaultTemperature() {
        var complete = evaluator.briefing(TUEK_LAK);
        assertEquals(AlertSeverity.INFO, complete.evidence().severity());
        assertEquals(30, complete.evidence().primary().value());
        ((ObjectNode) day.get("hourly")).remove("temperature_2m");
        assertEquals(State.UNKNOWN, evaluator.briefing(TUEK_LAK).state());
    }

    @Test void provinceCodesGetNoFieldAdvice() {
        assertEquals(AlertSuppressionReason.SCOPE_MISMATCH, evaluator.irrigation(PHNOM_PENH, RICE).reason());
    }
}
