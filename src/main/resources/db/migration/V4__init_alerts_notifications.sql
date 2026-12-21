CREATE TABLE alert_rules (
    id BIGSERIAL PRIMARY KEY,
    location_code VARCHAR(8) NOT NULL,
    metric VARCHAR(32) NOT NULL,
    threshold DOUBLE PRECISION NOT NULL,
    severity VARCHAR(20) NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE weather_alerts (
    id BIGSERIAL PRIMARY KEY,
    location_code VARCHAR(8) NOT NULL,
    metric VARCHAR(32) NOT NULL,
    observed_value DOUBLE PRECISION,
    threshold DOUBLE PRECISION,
    severity VARCHAR(20) NOT NULL,
    message_en TEXT NOT NULL,
    message_kh TEXT NOT NULL,
    triggered_at TIMESTAMPTZ NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE
);

CREATE TABLE notification_subscriptions (
    id BIGSERIAL PRIMARY KEY,
    location_code VARCHAR(8) NOT NULL,
    channel VARCHAR(20) NOT NULL,
    target VARCHAR(255) NOT NULL,
    language VARCHAR(8) NOT NULL DEFAULT 'km',
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE notification_logs (
    id BIGSERIAL PRIMARY KEY,
    subscription_id BIGINT,
    channel VARCHAR(20) NOT NULL,
    target VARCHAR(255) NOT NULL,
    message TEXT NOT NULL,
    status VARCHAR(20) NOT NULL,
    sent_at TIMESTAMPTZ NOT NULL,
    error_message TEXT
);

CREATE INDEX idx_alert_rules_location ON alert_rules(location_code);
CREATE INDEX idx_weather_alerts_location ON weather_alerts(location_code, triggered_at DESC);
CREATE INDEX idx_notif_subs_location ON notification_subscriptions(location_code);

INSERT INTO alert_rules (location_code, metric, threshold, severity, active, created_at)
VALUES
('12', 'TEMP_C', 38.0, 'HIGH', TRUE, NOW()),
('12', 'PRECIP_MM', 20.0, 'HIGH', TRUE, NOW()),
('12', 'UV', 9.0, 'MEDIUM', TRUE, NOW()),
('12', 'PM25', 55.5, 'HIGH', TRUE, NOW());
