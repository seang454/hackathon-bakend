package rupp.co.weather.features.alerts.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import rupp.co.weather.features.alerts.domain.WeatherAlert;
import rupp.co.weather.features.alerts.repository.WeatherAlertRepository;

import java.util.List;

@Service
@RequiredArgsConstructor
public class AlertDispatch {
    private final JdbcTemplate jdbc;
    private final WeatherAlertRepository alerts;

    @Transactional
    public void resolve(long ruleId) {
        jdbc.update("UPDATE weather_alerts SET active=false WHERE rule_id=? AND active", ruleId);
    }

    // The conditional update serializes competing schedulers for this rule.
    @Transactional
    public boolean record(WeatherAlert alert) {
        int claimed = jdbc.update("""
                UPDATE alert_rules SET last_triggered_at = now()
                WHERE id = ? AND active
                  AND (last_triggered_at IS NULL OR last_triggered_at <= now() - interval '3 hours')
                """, alert.getRuleId());
        if (claimed == 0) return false;
        resolve(alert.getRuleId());
        alerts.saveAndFlush(alert);
        jdbc.update("""
                INSERT INTO alert_deliveries(alert_id, subscription_id)
                SELECT ?, s.id FROM notification_subscriptions s
                JOIN alert_rules r ON r.location_code = s.location_code
                WHERE r.id = ? AND s.active AND (r.user_id IS NULL OR s.user_id = r.user_id)
                """, alert.getId(), alert.getRuleId());
        return true;
    }

    /**
     * Atomically claims a per-(location, metric, channelKey) anti-spam cooldown, persists the
     * structured WeatherAlert (rule_id = NULL), and queues alert_deliveries for eligible subscriptions.
     */
    @Transactional
    public boolean recordSubscriptionAlert(
            WeatherAlert alert,
            List<Long> subscriptionIds,
            int cooldownHours,
            String channelKey
    ) {
        int claimed = jdbc.update("""
                INSERT INTO alert_cooldowns(location_code, metric, channel, last_sent_at)
                VALUES (?, ?, ?, now())
                ON CONFLICT (location_code, metric, channel)
                DO UPDATE SET last_sent_at = EXCLUDED.last_sent_at
                WHERE alert_cooldowns.last_sent_at <= now() - (? * interval '1 hour')
                """, alert.getLocationCode(), alert.getMetric(), channelKey, cooldownHours);
        if (claimed == 0) return false;

        jdbc.update(
                "UPDATE weather_alerts SET active = false WHERE rule_id IS NULL AND location_code = ? AND metric = ? AND active",
                alert.getLocationCode(), alert.getMetric()
        );
        alerts.saveAndFlush(alert);

        if (subscriptionIds != null && !subscriptionIds.isEmpty()) {
            for (Long subId : subscriptionIds) {
                jdbc.update(
                        "INSERT INTO alert_deliveries(alert_id, subscription_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
                        alert.getId(), subId
                );
            }
        }
        return true;
    }
}
