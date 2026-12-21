ALTER TABLE alert_rules
    ADD COLUMN user_id BIGINT;

ALTER TABLE notification_subscriptions
    ADD COLUMN user_id BIGINT;

CREATE INDEX idx_alert_rules_user ON alert_rules(user_id);
CREATE INDEX idx_notif_subs_user ON notification_subscriptions(user_id);
