package rupp.co.weather.features.alerts.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import rupp.co.weather.features.alerts.domain.WeatherAlert;
import rupp.co.weather.features.alerts.repository.WeatherAlertRepository;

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
}
