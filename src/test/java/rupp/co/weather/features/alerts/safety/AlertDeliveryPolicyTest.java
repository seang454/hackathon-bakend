package rupp.co.weather.features.alerts.safety;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import rupp.co.weather.common.resilience.CircuitBreakerRegistry;
import rupp.co.weather.features.agriculture.repository.CropProfileRepository;
import rupp.co.weather.features.alerts.domain.AlertRule;
import rupp.co.weather.features.alerts.domain.WeatherAlert;
import rupp.co.weather.features.alerts.repository.AlertRuleRepository;
import rupp.co.weather.features.alerts.safety.AlertEvidence.*;
import rupp.co.weather.features.auth.domain.FavoriteLocation;
import rupp.co.weather.features.auth.repository.FavoriteLocationRepository;
import rupp.co.weather.features.billing.domain.SubscriptionPlan;
import rupp.co.weather.features.billing.service.BillingService;
import rupp.co.weather.features.notification.domain.NotificationSubscription;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static rupp.co.weather.features.alerts.safety.AlertSuppressionReason.*;
import static rupp.co.weather.features.alerts.safety.AlertType.*;
import static rupp.co.weather.features.alerts.safety.Fixtures.*;

class AlertDeliveryPolicyTest {
    private final AlertSafetyProperties properties = new AlertSafetyProperties();
    private final CircuitBreakerRegistry breakers = breakers();
    private final AlertRuleRepository rules = mock(AlertRuleRepository.class);
    private final FavoriteLocationRepository favorites = mock(FavoriteLocationRepository.class);
    private final CropProfileRepository crops = mock(CropProfileRepository.class);
    private final BillingService billing = mock(BillingService.class);
    private final AlertDeliveryPolicy policy = new AlertDeliveryPolicy(properties, validator(properties),
            new WeatherEvidenceCollector(null, null, null, breakers, validator(properties)), rules, favorites,
            new AgricultureAlertEvaluator(null, null, crops, null, properties), billing, JSON);
    private final OffsetDateTime noon = at(12);
    private final OffsetDateTime night = at(23);

    @BeforeEach void setUp() {
        when(crops.findById("RICE_WET")).thenReturn(Optional.of(RICE));
    }

    private static WeatherAlert alert(AlertType type, AlertEvidence e, Long userId) {
        return WeatherAlert.builder().id(1L).alertType(type.name()).metric(e.metric()).locationCode(e.locationCode())
                .severity(e.severity().name()).observedValue(e.primary().value()).userId(userId).cropCode("RICE_WET").ruleId(7L)
                .evidenceJson(JSON.writeValueAsString(e)).active(true).build();
    }

    private static NotificationSubscription sub(String channel, Long userId) {
        return NotificationSubscription.builder().id(5L).userId(userId).locationCode("120404").channel(channel)
                .target("x").language("km").active(true).build();
    }

    @Test void freshHighRainGoesToBothChannelsAndModerateOnlyToTelegram() {
        var high = alert(PUBLIC_HAZARD, rain(38.5, AlertSeverity.HIGH, noon), null);
        assertTrue(policy.check(high, sub("TELEGRAM", 1L), noon).isEmpty());
        assertTrue(policy.check(high, sub("EMAIL", 1L), noon).isEmpty());
        var moderate = alert(PUBLIC_HAZARD, rain(25, AlertSeverity.MODERATE, noon), null);
        assertTrue(policy.check(moderate, sub("TELEGRAM", 1L), noon).isEmpty());
        assertEquals(Optional.of(CHANNEL_NOT_APPLICABLE), policy.check(moderate, sub("EMAIL", 1L), noon));
    }

    // 23
    @Test void quietHoursStopHighAlertsOnEveryChannel() {
        var high = alert(PUBLIC_HAZARD, rain(38.5, AlertSeverity.HIGH, night), null);
        assertEquals(Optional.of(QUIET_HOURS), policy.check(high, sub("TELEGRAM", 1L), night));
        assertEquals(Optional.of(QUIET_HOURS), policy.check(high, sub("EMAIL", 1L), night));
        assertEquals(Optional.of(QUIET_HOURS), policy.route(PUBLIC_HAZARD, rain(38.5, AlertSeverity.HIGH, noon), "EMAIL", at(5)));
        assertTrue(policy.route(PUBLIC_HAZARD, rain(38.5, AlertSeverity.HIGH, noon), "EMAIL", at(6)).isEmpty());
        assertEquals(Optional.of(QUIET_HOURS), policy.route(PUBLIC_HAZARD, rain(38.5, AlertSeverity.HIGH, noon), "EMAIL", at(22)));
    }

    // 24, 25
    @Test void onlyAnAuthorisedVerifiedCorroboratedHazardBreaksQuietHours() {
        var extreme = rain(120, AlertSeverity.EXTREME, night).toBuilder().corroboration(Corroboration.OFFICIAL).build();
        assertFalse(policy.emergency(PUBLIC_HAZARD, extreme), "the switch is off by default");
        properties.setEmergencyBypassEnabled(true);
        assertTrue(policy.check(alert(PUBLIC_HAZARD, extreme, null), sub("TELEGRAM", 1L), night).isEmpty());
        assertFalse(policy.emergency(PERSONAL_REMINDER, extreme));
        assertFalse(policy.emergency(PUBLIC_HAZARD, extreme.toBuilder().severity(AlertSeverity.HIGH).build()));
        assertFalse(policy.emergency(PUBLIC_HAZARD, extreme.toBuilder().corroboration(Corroboration.SINGLE_SOURCE).build()));
        assertFalse(policy.emergency(PUBLIC_HAZARD, extreme.toBuilder().verification(Verification.UNVERIFIED).build()));
    }

    // 32
    @Test void expiredOrResolvedAlertsAreNotDelivered() {
        var a = alert(PUBLIC_HAZARD, rain(38.5, AlertSeverity.HIGH, noon.minusHours(3)), null);
        assertEquals(Optional.of(STALE_EVIDENCE), policy.check(a, sub("TELEGRAM", 1L), noon));
        a.setLifecycle("UNVERIFIED");
        assertEquals(Optional.of(ALERT_NOT_ACTIVE), policy.check(a, sub("TELEGRAM", 1L), noon));
        a.setLifecycle("ACTIVE");
        a.setActive(false);
        assertEquals(Optional.of(ALERT_NOT_ACTIVE), policy.check(a, sub("TELEGRAM", 1L), noon));
    }

    // 18
    @Test void breakerThatOpensAfterQueueingStopsDelivery() {
        var a = alert(PUBLIC_HAZARD, rain(38.5, AlertSeverity.HIGH, noon), null);
        var breaker = breakers.getOrCreate(WeatherEvidenceCollector.FORECAST_API);
        for (int i = 0; i < 20; i++) {
            try {
                breaker.execute(() -> { throw new IllegalStateException("down"); });
            } catch (RuntimeException expected) { /* opening the breaker */ }
        }
        assertEquals(Optional.of(CIRCUIT_OPEN), policy.check(a, sub("TELEGRAM", 1L), noon));
    }

    @Test void columnsThatDisagreeWithTheEvidenceAreRejected() {
        var a = alert(PUBLIC_HAZARD, rain(25, AlertSeverity.MODERATE, noon), null);
        a.setSeverity("EXTREME");
        assertEquals(Optional.of(UNVERIFIED_EVIDENCE), policy.check(a, sub("TELEGRAM", 1L), noon));
        a.setEvidenceJson(null);
        assertEquals(Optional.of(MISSING_EVIDENCE), policy.check(a, sub("TELEGRAM", 1L), noon));
    }

    // 38
    @Test void personalAlertsStayWithTheirOwnerAndPaidAdviceNeedsAPlan() {
        var advice = alert(PERSONAL_ADVISORY, evidence("AGRI_SPRAY", 80, "%", 60, AlertSeverity.ADVISORY, noon).toBuilder()
                .primary(new Reading("RAIN_PROBABILITY_PCT", 80., "%", 60)).build(), 1L);
        assertEquals(Optional.of(RECIPIENT_MISMATCH), policy.check(advice, sub("TELEGRAM", 2L), noon));
        assertEquals(Optional.of(NOT_ENTITLED), policy.check(advice, sub("TELEGRAM", 1L), noon));
        when(billing.getEffectivePlan(1L)).thenReturn(SubscriptionPlan.builder().code("FREE").build());
        assertEquals(Optional.of(NOT_ENTITLED), policy.check(advice, sub("TELEGRAM", 1L), noon));
        when(billing.getEffectivePlan(1L)).thenReturn(SubscriptionPlan.builder().code("PRO_FARM").build());
        assertEquals(Optional.of(MISSING_CROP), policy.check(advice, sub("TELEGRAM", 1L), noon));
        when(favorites.findByUserIdOrderByCreatedAtDesc(1L)).thenReturn(List.of(
                FavoriteLocation.builder().userId(1L).locationCode("120404").cropCode("RICE_WET").build()));
        assertTrue(policy.check(advice, sub("TELEGRAM", 1L), noon).isEmpty());
        when(billing.getEffectivePlan(1L)).thenThrow(new IllegalStateException("down"));
        assertEquals(Optional.of(NOT_ENTITLED), policy.check(advice, sub("TELEGRAM", 1L), noon));
    }

    @Test void deletedOrForeignRulesDoNotDeliver() {
        var a = alert(PERSONAL_REMINDER, rain(38.5, AlertSeverity.ADVISORY, noon), 1L);
        assertEquals(Optional.of(RULE_INACTIVE), policy.check(a, sub("EMAIL", 1L), noon));
        when(rules.findById(7L)).thenReturn(Optional.of(AlertRule.builder().id(7L).userId(1L).active(true).build()));
        assertTrue(policy.check(a, sub("EMAIL", 1L), noon).isEmpty());
        when(rules.findById(7L)).thenReturn(Optional.of(AlertRule.builder().id(7L).userId(9L).active(true).build()));
        assertEquals(Optional.of(RECIPIENT_MISMATCH), policy.check(a, sub("EMAIL", 1L), noon));
    }

    @Test void switchesStopDelivery() {
        var e = rain(38.5, AlertSeverity.HIGH, noon);
        properties.setDisabledMetrics(List.of("precip_mm"));
        assertEquals(Optional.of(METRIC_DISABLED), policy.route(PUBLIC_HAZARD, e, "TELEGRAM", noon));
        properties.setDeliveryEnabled(false);
        assertEquals(Optional.of(DELIVERY_DISABLED), policy.route(PUBLIC_HAZARD, e, "TELEGRAM", noon));
        assertFalse(new AlertSafetyProperties().metricEnabled("FLOOD"));
    }
}
