package rupp.co.weather.features.alerts.safety;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import rupp.co.weather.features.alerts.domain.WeatherAlert;
import rupp.co.weather.features.alerts.repository.WeatherAlertRepository;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Owns every state change of an alert. The incident row is locked for each change, so several application
 * instances evaluating the same condition produce one alert and one set of deliveries.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AlertLifecycleService {

    private final JdbcTemplate jdbc;
    private final WeatherAlertRepository alerts;
    private final AlertSafetyProperties properties;

    public record IncidentKey(String locationCode, String metric, long userId, String cropCode, long ruleId) {
        public static IncidentKey of(WeatherAlert a) {
            return new IncidentKey(a.getLocationCode(), a.getMetric(), a.getUserId() == null ? 0 : a.getUserId(),
                    a.getCropCode() == null ? "" : a.getCropCode(), a.getRuleId() == null ? 0 : a.getRuleId());
        }

        public static IncidentKey area(String locationCode, String metric) {
            return new IncidentKey(locationCode, metric, 0, "", 0);
        }

        private Object[] args(Object... before) {
            Object[] all = java.util.Arrays.copyOf(before, before.length + 5);
            all[before.length] = locationCode;
            all[before.length + 1] = metric;
            all[before.length + 2] = userId;
            all[before.length + 3] = cropCode;
            all[before.length + 4] = ruleId;
            return all;
        }
    }

    /** NOTIFIED queued external messages; RECORDED is in-app only; REFRESHED updated the alert already shown. */
    public enum Outcome { NOTIFIED, RECORDED, REFRESHED, OUT_OF_ORDER }

    private record State(int severityRank, boolean cooling, OffsetDateTime lastEvidenceAt, Long alertId) {
    }

    private static final String KEY = " WHERE location_code = ? AND metric = ? AND user_id = ? AND crop_code = ? AND rule_id = ?";

    /**
     * External messages go out when no cooldown is running, or when the severity is strictly higher than the one
     * last sent. With no eligible recipient the cooldown is not used up, so a condition that starts during quiet
     * hours can still be sent in the morning if fresh evidence confirms it then.
     */
    @Transactional
    public Outcome raise(WeatherAlert alert, List<Long> subscriptionIds, Duration cooldown, OffsetDateTime evidenceTime) {
        OffsetDateTime evidenceAt = stored(evidenceTime);
        IncidentKey key = IncidentKey.of(alert);
        jdbc.update("""
                INSERT INTO alert_incident_state(location_code, metric, user_id, crop_code, rule_id)
                VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING""", key.args());
        State state = state(key, cooldown, true);
        if (outdated(state, evidenceAt)) return Outcome.OUT_OF_ORDER;

        int rank = AlertSeverity.valueOf(alert.getSeverity()).ordinal();
        boolean notify = !subscriptionIds.isEmpty() && (!state.cooling() || rank > state.severityRank());
        WeatherAlert existing = open(state);
        alert.setLifecycle(AlertLifecycle.ACTIVE.name());
        alert.setActive(true);

        Outcome outcome;
        if (notify) {
            if (existing != null) close(existing, AlertLifecycle.SUPERSEDED, "NEWER_ALERT");
            alerts.saveAndFlush(alert);
            if (alert.isExplain()) {
                jdbc.update("UPDATE weather_alerts SET explanation_state = 'PENDING', explanation_due_at = now() + ? * interval '1 second' WHERE id = ?",
                        properties.getAiExplanationMaxWait().toSeconds(), alert.getId());
            }
            for (Long subscription : subscriptionIds) {
                jdbc.update("INSERT INTO alert_deliveries(alert_id, subscription_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
                        alert.getId(), subscription);
            }
            outcome = Outcome.NOTIFIED;
        } else if (existing != null) {
            alert.setId(existing.getId());
            alert.setTriggeredAt(existing.getTriggeredAt());
            // The explanation was written for the earlier severity.
            if (!existing.getSeverity().equals(alert.getSeverity())) {
                jdbc.update("UPDATE weather_alerts SET explanation_state = 'NONE', explanation_en = NULL, explanation_kh = NULL "
                        + "WHERE id = ? AND explanation_state IS NOT NULL", existing.getId());
            }
            alerts.saveAndFlush(alert);
            outcome = Outcome.REFRESHED;
        } else {
            alerts.saveAndFlush(alert);
            outcome = Outcome.RECORDED;
        }
        jdbc.update("UPDATE alert_incident_state SET alert_id = ?, last_evidence_at = ?" + KEY,
                key.args(alert.getId(), evidenceAt));
        if (notify) {
            jdbc.update("UPDATE alert_incident_state SET severity_rank = ?, last_notified_at = now()" + KEY, key.args(rank));
        }
        return outcome;
    }

    /** Unlocked preview of {@link #raise}, used only to avoid paying for AI wording nobody will receive. */
    @Transactional(readOnly = true)
    public boolean wouldNotify(IncidentKey key, AlertSeverity severity, List<Long> subscriptionIds, Duration cooldown) {
        if (subscriptionIds.isEmpty()) return false;
        State state = state(key, cooldown, false);
        return state == null || !state.cooling() || severity.ordinal() > state.severityRank();
    }

    /** Only valid evidence below the threshold may resolve an alert. */
    @Transactional
    public boolean clear(IncidentKey key, OffsetDateTime evidenceTime) {
        OffsetDateTime evidenceAt = stored(evidenceTime);
        State state = state(key, Duration.ZERO, true);
        if (state == null || outdated(state, evidenceAt)) return false;
        WeatherAlert existing = open(state);
        if (existing != null) close(existing, AlertLifecycle.RESOLVED, "CONDITIONS_BELOW_THRESHOLD");
        jdbc.update("UPDATE alert_incident_state SET alert_id = NULL, last_evidence_at = ?" + KEY, key.args(evidenceAt));
        return existing != null;
    }

    /**
     * The condition can no longer be checked. The alert stays visible, marked as unconfirmed, until its own
     * evidence expires, because removing it would look like an all-clear. Nothing more is sent for it.
     */
    @Transactional
    public void markUnverified(IncidentKey key, AlertSuppressionReason reason) {
        State state = state(key, Duration.ZERO, true);
        WeatherAlert existing = state == null ? null : open(state);
        if (existing == null || !AlertLifecycle.ACTIVE.name().equals(existing.getLifecycle())) return;
        existing.setLifecycle(AlertLifecycle.UNVERIFIED.name());
        existing.setResolutionReason(reason.name());
        alerts.saveAndFlush(existing);
        cancelDeliveries(existing.getId(), reason.name());
    }

    @Transactional
    public void withdrawRule(long ruleId) {
        for (WeatherAlert a : alerts.findByRuleIdAndActiveTrue(ruleId)) close(a, AlertLifecycle.RESOLVED, "RULE_DELETED");
    }

    /** Also covers rows without an expiry, which only a release older than V16 can write. */
    @Transactional
    public int expire() {
        List<Long> expired = jdbc.queryForList("""
                UPDATE weather_alerts SET active = FALSE, lifecycle = 'EXPIRED', resolved_at = now(), resolution_reason = 'EVIDENCE_EXPIRED'
                WHERE active AND (expires_at IS NULL OR expires_at <= now()) RETURNING id""", Long.class);
        expired.forEach(id -> cancelDeliveries(id, "EVIDENCE_EXPIRED"));
        return expired.size();
    }

    private void close(WeatherAlert alert, AlertLifecycle lifecycle, String reason) {
        alert.setActive(false);
        alert.setLifecycle(lifecycle.name());
        alert.setResolvedAt(OffsetDateTime.now());
        alert.setResolutionReason(reason);
        alerts.saveAndFlush(alert);
        cancelDeliveries(alert.getId(), reason);
        log.info("alert_closed alert={} location={} metric={} lifecycle={} reason={}",
                alert.getId(), alert.getLocationCode(), alert.getMetric(), lifecycle, reason);
    }

    /** Deliveries already handed to a provider (SENDING) are left for the sender to finish and record. */
    private void cancelDeliveries(long alertId, String reason) {
        jdbc.update("""
                WITH gone AS (DELETE FROM alert_deliveries WHERE alert_id = ? AND state = 'PENDING' RETURNING subscription_id, alert_id)
                INSERT INTO notification_logs(subscription_id, channel, target, message, status, sent_at, error_message, event_type, user_id, alert_id)
                SELECT s.id, s.channel, s.target, 'Not sent: ' || ?, 'SUPPRESSED', now(), ?, 'WEATHER_ALERT_SUPPRESSED', s.user_id, gone.alert_id
                FROM gone JOIN notification_subscriptions s ON s.id = gone.subscription_id""", alertId, reason, reason);
    }

    private WeatherAlert open(State state) {
        if (state.alertId() == null) return null;
        return alerts.findById(state.alertId()).filter(WeatherAlert::isActive).orElse(null);
    }

    /** PostgreSQL keeps microseconds; without this the same evidence could look older than its stored copy. */
    private static OffsetDateTime stored(OffsetDateTime time) {
        return time.truncatedTo(ChronoUnit.MICROS);
    }

    private static boolean outdated(State state, OffsetDateTime evidenceAt) {
        return state.lastEvidenceAt() != null && evidenceAt.isBefore(state.lastEvidenceAt());
    }

    private State state(IncidentKey key, Duration cooldown, boolean lock) {
        return jdbc.query("SELECT severity_rank, coalesce(last_notified_at > now() - ? * interval '1 second', FALSE), "
                        + "last_evidence_at, alert_id FROM alert_incident_state" + KEY + (lock ? " FOR UPDATE" : ""),
                (rs, n) -> new State(rs.getInt(1), rs.getBoolean(2), rs.getObject(3, OffsetDateTime.class), rs.getObject(4, Long.class)),
                key.args(cooldown.toSeconds())).stream().findFirst().orElse(null);
    }
}
