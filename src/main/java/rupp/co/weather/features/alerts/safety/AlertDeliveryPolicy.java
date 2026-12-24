package rupp.co.weather.features.alerts.safety;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import rupp.co.weather.features.alerts.domain.WeatherAlert;
import rupp.co.weather.features.alerts.repository.AlertRuleRepository;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Corroboration;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Verification;
import rupp.co.weather.features.auth.repository.FavoriteLocationRepository;
import rupp.co.weather.features.billing.domain.SubscriptionPlan;
import rupp.co.weather.features.billing.service.BillingService;
import rupp.co.weather.features.notification.domain.NotificationSubscription;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.Optional;

import static rupp.co.weather.features.alerts.safety.AlertSuppressionReason.*;
import static rupp.co.weather.features.weather.service.ForecastQuality.CAMBODIA;

/** The only place that decides whether an alert may leave the application. When in doubt it says no. */
@Slf4j
@Component
@RequiredArgsConstructor
public class AlertDeliveryPolicy {

    private final AlertSafetyProperties properties;
    private final AlertEvidenceValidator validator;
    private final WeatherEvidenceCollector collector;
    private final AlertRuleRepository rules;
    private final FavoriteLocationRepository favorites;
    private final AgricultureAlertEvaluator agriculture;
    private final BillingService billing;
    private final ObjectMapper json;

    /** Checked while evaluating, so an alert nobody may receive does not use up its cooldown. */
    public Optional<AlertSuppressionReason> route(AlertType type, AlertEvidence evidence, String channel, OffsetDateTime now) {
        if (!properties.isDeliveryEnabled()) return Optional.of(DELIVERY_DISABLED);
        if (!properties.metricEnabled(evidence.metric())) return Optional.of(METRIC_DISABLED);
        int hour = now.atZoneSameInstant(CAMBODIA).getHour();
        if ((hour >= 22 || hour < 6) && !emergency(type, evidence)) return Optional.of(QUIET_HOURS);
        return channelApplies(type, evidence.metric(), evidence.severity(), channel, hour)
                ? Optional.empty() : Optional.of(CHANNEL_NOT_APPLICABLE);
    }

    /** Runs immediately before every send, against the current time and the current state of the recipient. */
    public Optional<AlertSuppressionReason> check(WeatherAlert alert, NotificationSubscription sub, OffsetDateTime now) {
        if (alert == null || !alert.isActive() || !AlertLifecycle.ACTIVE.name().equals(alert.getLifecycle())) return Optional.of(ALERT_NOT_ACTIVE);
        if (sub == null || !sub.isActive()) return Optional.of(SUBSCRIPTION_INACTIVE);
        if (alert.getEvidenceJson() == null || alert.getAlertType() == null) return Optional.of(MISSING_EVIDENCE);
        AlertEvidence evidence;
        AlertType type;
        try {
            evidence = json.readValue(alert.getEvidenceJson(), AlertEvidence.class);
            type = AlertType.valueOf(alert.getAlertType());
        } catch (JacksonException | IllegalArgumentException unreadable) {
            return Optional.of(MISSING_EVIDENCE);
        }
        if (!matches(alert, evidence)) return Optional.of(UNVERIFIED_EVIDENCE);
        var invalid = validator.validate(evidence, now);
        if (invalid.isPresent()) return invalid;
        if (collector.circuitOpen(evidence.integration())) return Optional.of(CIRCUIT_OPEN);
        if (!alert.getLocationCode().equals(sub.getLocationCode())) return Optional.of(SCOPE_MISMATCH);

        if (type != AlertType.PUBLIC_HAZARD) {
            if (alert.getUserId() == null || !alert.getUserId().equals(sub.getUserId())) return Optional.of(RECIPIENT_MISMATCH);
            if (type == AlertType.PERSONAL_REMINDER) {
                var rule = alert.getRuleId() == null ? null : rules.findById(alert.getRuleId()).orElse(null);
                if (rule == null || !rule.isActive()) return Optional.of(RULE_INACTIVE);
                if (!alert.getUserId().equals(rule.getUserId())) return Optional.of(RECIPIENT_MISMATCH);
            } else {
                if (!entitled(sub.getUserId())) return Optional.of(NOT_ENTITLED);
                if (!stillGrows(alert)) return Optional.of(MISSING_CROP);
            }
        }
        return route(type, evidence, sub.getChannel(), now);
    }

    /** A paid plan in force right now. Any doubt counts as not entitled. */
    public boolean entitled(Long userId) {
        if (userId == null) return false;
        try {
            SubscriptionPlan plan = billing.getEffectivePlan(userId);
            return plan != null && !"FREE".equalsIgnoreCase(plan.getCode());
        } catch (RuntimeException unavailable) {
            log.warn("alert_entitlement_unavailable error={}", unavailable.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Quiet hours can only be broken by a hazard the system itself established as exceptional. A user's rule, a UV
     * category or an unconfirmed model value never qualifies, whatever severity it carries.
     */
    boolean emergency(AlertType type, AlertEvidence e) {
        return properties.isEmergencyBypassEnabled() && type == AlertType.PUBLIC_HAZARD
                && e.severity() == AlertSeverity.EXTREME && e.verification() == Verification.VERIFIED
                && (e.corroboration() == Corroboration.CORROBORATED || e.corroboration() == Corroboration.OFFICIAL);
    }

    static boolean channelApplies(AlertType type, String metric, AlertSeverity severity, String channel, int hour) {
        if (severity == null || !("TELEGRAM".equals(channel) || "EMAIL".equals(channel))) return false;
        boolean telegram = "TELEGRAM".equals(channel);
        return switch (type) {
            case PERSONAL_REMINDER, BRIEFING -> true;
            case PERSONAL_ADVISORY -> telegram || "AGRI_IRRIGATE".equals(metric);
            case PUBLIC_HAZARD -> "UV".equals(metric) ? telegram && hour >= 10 && hour < 15
                    : severity.compareTo(AlertSeverity.HIGH) >= 0 || telegram && severity == AlertSeverity.MODERATE;
        };
    }

    private boolean stillGrows(WeatherAlert alert) {
        return agriculture.crop(alert.getCropCode()).isPresent()
                && favorites.findByUserIdOrderByCreatedAtDesc(alert.getUserId()).stream()
                .anyMatch(f -> alert.getLocationCode().equals(f.getLocationCode())
                        && alert.getCropCode().equalsIgnoreCase(f.getCropCode()));
    }

    /** The text shown to people comes from the columns, so they must still agree with the evidence. */
    private static boolean matches(WeatherAlert a, AlertEvidence e) {
        return e != null && e.primary() != null && e.severity() != null
                && a.getMetric().equals(e.metric()) && a.getLocationCode().equals(e.locationCode())
                && a.getSeverity().equals(e.severity().name())
                && a.getObservedValue() != null && a.getObservedValue().equals(e.primary().value());
    }
}
