-- Legacy alerts cannot be reliably assigned to a rule. Keep them for audit only.
ALTER TABLE weather_alerts ADD COLUMN rule_id BIGINT REFERENCES alert_rules(id);
CREATE INDEX idx_alert_rule_time ON weather_alerts(rule_id, triggered_at DESC);
ALTER TABLE alert_rules ADD COLUMN last_triggered_at TIMESTAMPTZ;

CREATE TABLE alert_deliveries (
    id BIGSERIAL PRIMARY KEY,
    alert_id BIGINT NOT NULL REFERENCES weather_alerts(id),
    subscription_id BIGINT NOT NULL REFERENCES notification_subscriptions(id),
    attempts INTEGER NOT NULL DEFAULT 0,
    due_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE(alert_id, subscription_id)
);
CREATE INDEX idx_delivery_due ON alert_deliveries(due_at);
