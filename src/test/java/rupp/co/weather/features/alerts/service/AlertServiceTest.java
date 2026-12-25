package rupp.co.weather.features.alerts.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.agriculture.repository.CropProfileRepository;
import rupp.co.weather.features.agriculture.service.AgricultureAdvisoryService;
import rupp.co.weather.features.alerts.domain.AlertRule;
import rupp.co.weather.features.alerts.domain.WeatherAlert;
import rupp.co.weather.features.alerts.dto.AlertRuleRequestDto;
import rupp.co.weather.features.alerts.repository.AlertRuleRepository;
import rupp.co.weather.features.alerts.repository.WeatherAlertRepository;
import rupp.co.weather.features.alerts.safety.*;
import rupp.co.weather.features.alerts.safety.AlertLifecycleService.IncidentKey;
import rupp.co.weather.features.alerts.safety.AlertLifecycleService.Outcome;
import rupp.co.weather.features.auth.domain.FavoriteLocation;
import rupp.co.weather.features.auth.repository.FavoriteLocationRepository;
import rupp.co.weather.features.location.dto.LocationSearchResultDto;
import rupp.co.weather.features.location.service.LocationService;
import rupp.co.weather.features.notification.domain.NotificationSubscription;
import rupp.co.weather.features.notification.repository.NotificationSubscriptionRepository;
import rupp.co.weather.features.weather.repository.UvSnapshotRepository;
import rupp.co.weather.features.weather.repository.WeatherSnapshotRepository;
import rupp.co.weather.features.weather.service.WeatherService;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static rupp.co.weather.features.alerts.safety.Fixtures.*;

/** Real evidence, severity, crop and wording components; storage and delivery are mocked. */
class AlertServiceTest {
    private final WeatherService weather = mock(WeatherService.class);
    private final LocationService locations = mock(LocationService.class);
    private final AlertRuleRepository rules = mock(AlertRuleRepository.class);
    private final NotificationSubscriptionRepository subs = mock(NotificationSubscriptionRepository.class);
    private final FavoriteLocationRepository favorites = mock(FavoriteLocationRepository.class);
    private final FloodBaselineRepository baselines = mock(FloodBaselineRepository.class);
    private final CropProfileRepository crops = mock(CropProfileRepository.class);
    private final AlertDeliveryPolicy delivery = mock(AlertDeliveryPolicy.class);
    private final AlertLifecycleService lifecycle = mock(AlertLifecycleService.class);
    private final AlertSafetyProperties properties = new AlertSafetyProperties();
    private final AlertEvidenceValidator validator = new AlertEvidenceValidator(properties);
    private final AlertLocationResolver resolver = new AlertLocationResolver(locations);
    private final WeatherEvidenceCollector collector = new WeatherEvidenceCollector(weather, mock(WeatherSnapshotRepository.class),
            mock(UvSnapshotRepository.class), breakers(), validator);
    private final AlertService service = new AlertService(rules, mock(WeatherAlertRepository.class), locations, weather, subs, favorites,
            baselines, properties, resolver, collector, new AlertSeverityPolicy(properties), new FloodRiskEvaluator(properties, validator),
            new AgricultureAlertEvaluator(weather, new AgricultureAdvisoryService(crops, weather), crops, collector, properties),
            delivery, lifecycle, new AlertContentAnalyzer(null, JSON, new AlertMessageRenderer(), new AlertAiGuardrail(resolver), properties), JSON);
    private final ObjectNode day = dryDay();

    @BeforeEach void setUp() {
        when(locations.getByCode("12")).thenReturn(new LocationSearchResultDto("province", "12", "12", "ភ្នំពេញ", "Phnom Penh", 11.55, 104.9));
        when(locations.getByCode("120404")).thenReturn(new LocationSearchResultDto("commune", "120404", "12", "ទឹកល្អក់ទី ១", "Tuek L'ak Ti Muoy", 11.56, 104.9));
        when(crops.findById("RICE_WET")).thenReturn(Optional.of(RICE));
        when(crops.findById("CASSAVA")).thenReturn(Optional.of(CASSAVA));
        when(weather.getForecast("120404")).thenReturn(forecast(TUEK_LAK, day));
        when(delivery.route(any(), any(), any(), any())).thenReturn(Optional.empty());
        when(lifecycle.raise(any(), any(), any(), any())).thenReturn(Outcome.NOTIFIED);
        subscribe(sub(1, 101), sub(2, 102));
    }

    private static NotificationSubscription sub(long id, long user) {
        return NotificationSubscription.builder().id(id).userId(user).locationCode("120404").channel("TELEGRAM").target("1").language("km").active(true).build();
    }

    private void subscribe(NotificationSubscription... all) {
        when(subs.findByActiveTrueOrderByCreatedAtDesc()).thenReturn(List.of(all));
        for (var s : all) when(subs.findByUserIdAndActiveTrueOrderByCreatedAtDesc(s.getUserId())).thenReturn(List.of(s));
    }

    private void farmer(long user, String crop) {
        when(delivery.entitled(user)).thenReturn(true);
        when(favorites.findByUserIdOrderByCreatedAtDesc(user)).thenReturn(List.of(
                FavoriteLocation.builder().userId(user).locationCode("120404").label("x").cropCode(crop).build()));
    }

    private void rule(Long user, String metric, double threshold) {
        when(rules.findByActiveTrueOrderByIdAsc()).thenReturn(List.of(AlertRule.builder().id(7L).userId(user)
                .locationCode("120404").metric(metric).threshold(threshold).severity("CRITICAL").active(true).build()));
    }

    // 1
    @Test void dryDayRaisesNothingAndClearsKnownConditions() {
        assertTrue(service.evaluateSubscribedLocations().isEmpty());
        verify(lifecycle, never()).raise(any(), any(), any(), any());
        verify(lifecycle).clear(eq(IncidentKey.area("120404", "PRECIP_MM")), any());
    }

    // 7
    @Test void heavyRainReachesEverySubscriberOnceWithItsEvidence() {
        fill(day, "hourly", "precipitation", 38.5, 168);
        var raised = service.evaluateSubscribedLocations();
        assertEquals(List.of("PRECIP_MM"), raised.stream().map(WeatherAlert::getMetric).toList());
        WeatherAlert a = raised.getFirst();
        verify(lifecycle).raise(eq(a), eq(List.of(1L, 2L)), any(), any());
        assertEquals("HIGH", a.getSeverity());
        assertEquals("mm", a.getUnit());
        assertEquals(60, a.getPeriodMinutes());
        assertEquals("MODEL_ESTIMATE", a.getEvidenceKind());
        assertEquals("Tuek L'ak Ti Muoy, Phnom Penh", a.getLocationNameEn());
        assertNotNull(a.getExpiresAt());
        assertEquals(38.5, JSON.readValue(a.getEvidenceJson(), AlertEvidence.class).primary().value());
    }

    // 31, 37
    @Test void providerFailureNeitherWarnsNorGivesAnAllClear() {
        when(weather.getForecast("120404")).thenThrow(new IllegalStateException("down"));
        assertTrue(service.evaluateSubscribedLocations().isEmpty());
        verify(lifecycle, never()).raise(any(), any(), any(), any());
        verify(lifecycle, never()).clear(any(), any());
        verify(lifecycle).markUnverified(IncidentKey.area("120404", "PRECIP_MM"), AlertSuppressionReason.SOURCE_UNAVAILABLE);
    }

    // 33, 38
    @Test void eachFarmerGetsOnlyTheirOwnCrop() {
        fill(day, "hourly", "soil_moisture_3_to_9cm", .10, 168);
        when(crops.findById("VEGETABLES")).thenReturn(Optional.of(rupp.co.weather.features.agriculture.domain.CropProfile.builder().code("VEGETABLES").nameEn("Leafy Vegetables").nameKh("បន្លែស្លឹក")
                .minTempC(18).maxTempC(33).maxSprayWindKph(10).dailyWaterNeedMm(5).minSoilMoisture(.24).build()));
        farmer(101, "VEGETABLES");
        farmer(102, "CASSAVA");
        service.evaluateSubscribedLocations();
        var alerts = ArgumentCaptor.forClass(WeatherAlert.class);
        verify(lifecycle, times(2)).raise(alerts.capture(), any(), any(), any());
        assertEquals(List.of("VEGETABLES", "CASSAVA"), alerts.getAllValues().stream().map(WeatherAlert::getCropCode).toList());
        assertEquals(List.of(101L, 102L), alerts.getAllValues().stream().map(WeatherAlert::getUserId).toList());
        assertTrue(alerts.getAllValues().get(1).getHappeningEn().startsWith("Cassava in Tuek L'ak Ti Muoy"));
        verify(lifecycle).raise(eq(alerts.getAllValues().get(0)), eq(List.of(1L)), any(), any());
        verify(lifecycle).raise(eq(alerts.getAllValues().get(1)), eq(List.of(2L)), any(), any());
    }

    @Test void noPlanOrNoCropMeansNoFarmAdvice() {
        fill(day, "hourly", "soil_moisture_3_to_9cm", .10, 168);
        farmer(101, null);
        service.evaluateSubscribedLocations();
        assertEquals(0, service.sendDailyMorningBriefings());
        verify(lifecycle, never()).raise(any(), any(), any(), any());
    }

    @Test void briefingUsesTheSavedCropAndLocation() {
        farmer(102, "CASSAVA");
        assertEquals(1, service.sendDailyMorningBriefings());
        var a = ArgumentCaptor.forClass(WeatherAlert.class);
        verify(lifecycle).raise(a.capture(), eq(List.of(2L)), any(), any());
        assertEquals("INFO", a.getValue().getSeverity());
        assertTrue(a.getValue().getHappeningEn().contains("Cassava"));
        assertTrue(a.getValue().getHappeningEn().contains("30.0 °C"));
    }

    // 9, 24
    @Test void userRuleIsAReminderForItsOwnerOnly() {
        rule(101L, "WIND_KPH", 5);
        var raised = service.evaluateAllRules().getFirst();
        verify(lifecycle).raise(any(), eq(List.of(1L)), any(), any());
        assertEquals("PERSONAL_REMINDER", raised.getAlertType());
        assertEquals("ADVISORY", raised.getSeverity(), "a user's CRITICAL label is not a hazard severity");
        assertEquals(6, raised.getObservedValue(), "WIND_KPH stays sustained wind, not gust");
    }

    @Test void ownerlessRulesDoNotDuplicatePublicAlerts() {
        fill(day, "hourly", "precipitation", 38.5, 168);
        rule(null, "PRECIP_MM", 20);
        assertTrue(service.evaluateAllRules().isEmpty());
        rule(101L, "PRECIP_MM", 20);
        service.evaluateAllRules();
        verify(lifecycle).raise(any(), eq(List.of()), any(), any());
    }

    // 2, 3
    @Test void floodIsOffByDefaultAndUnknownWithoutABaseline() {
        service.evaluateSubscribedLocations();
        verify(weather, never()).getFloodForecast(any());
        when(weather.getFloodForecast("120404")).thenReturn(river(45_000));
        var risk = service.getFloodRisk("120404");
        assertEquals("UNKNOWN", risk.riskLevel());
        assertNull(risk.peak7DayDischargeM3s());
        when(baselines.findByLocationCodeAndCalendarMonthAndValidatedAtIsNotNull(any(), any())).thenReturn(Optional.of(baseline()));
        assertEquals("UNKNOWN", service.getFloodRisk("120404").riskLevel(), "high but not rising");
    }

    @Test void switchStopsEvaluation() {
        properties.setEvaluationEnabled(false);
        fill(day, "hourly", "precipitation", 38.5, 168);
        assertTrue(service.evaluateSubscribedLocations().isEmpty());
        verify(weather, never()).getForecast(any());
    }

    @Test void unnamedLocationIsNeverAlerted() {
        when(locations.getByCode("120404")).thenReturn(new LocationSearchResultDto("commune", "120404", "12", "", "120404", 11.56, 104.9));
        fill(day, "hourly", "precipitation", 38.5, 168);
        assertTrue(service.evaluateSubscribedLocations().isEmpty());
    }

    @Test void rulesNeedAPossibleThresholdAndKnownSeverity() {
        assertThrows(ApiException.class, () -> service.createRule(1L, new AlertRuleRequestDto("120404", "TEMP_C", 500., "HIGH")));
        assertThrows(ApiException.class, () -> service.createRule(1L, new AlertRuleRequestDto("120404", "TEMP_C", 38., "EXTREME")));
        when(rules.findById(7L)).thenReturn(Optional.of(AlertRule.builder().id(7L).userId(1L).active(true).build()));
        assertThrows(ApiException.class, () -> service.deleteRule(2L, false, 7L));
        verify(lifecycle, never()).withdrawRule(anyLong());
        service.deleteRule(1L, false, 7L);
        verify(lifecycle).withdrawRule(7L);
    }
}
