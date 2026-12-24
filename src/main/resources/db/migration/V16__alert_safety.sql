-- Evidence, lifecycle and recipient columns for alerts. Everything is additive so the previous release can
-- still run against this schema. No alert, delivery log or cooldown history is deleted.

ALTER TABLE weather_alerts
    ADD COLUMN lifecycle         VARCHAR(16) NOT NULL DEFAULT 'ACTIVE'
        CHECK (lifecycle IN ('ACTIVE', 'RESOLVED', 'UNVERIFIED', 'EXPIRED', 'SUPERSEDED')),
    ADD COLUMN alert_type        VARCHAR(24),
    ADD COLUMN user_id           BIGINT,
    ADD COLUMN crop_code         VARCHAR(32),
    ADD COLUMN resolved_at       TIMESTAMPTZ,
    ADD COLUMN resolution_reason VARCHAR(64),
    ADD COLUMN provider          VARCHAR(80),
    ADD COLUMN evidence_kind     VARCHAR(24),
    ADD COLUMN evidence_scope    VARCHAR(24),
    ADD COLUMN unit              VARCHAR(16),
    ADD COLUMN period_minutes    INTEGER,
    ADD COLUMN observed_at       TIMESTAMPTZ,
    ADD COLUMN issued_at         TIMESTAMPTZ,
    ADD COLUMN valid_from        TIMESTAMPTZ,
    ADD COLUMN valid_to          TIMESTAMPTZ,
    ADD COLUMN retrieved_at      TIMESTAMPTZ,
    ADD COLUMN expires_at        TIMESTAMPTZ,
    ADD COLUMN verification      VARCHAR(16),
    ADD COLUMN corroboration     VARCHAR(16),
    ADD COLUMN rule_version      VARCHAR(24),
    ADD COLUMN location_name_en  VARCHAR(255),
    ADD COLUMN location_name_kh  VARCHAR(255),
    ADD COLUMN evidence_json     TEXT;

CREATE INDEX idx_weather_alerts_owner ON weather_alerts(user_id, location_code) WHERE active;

-- One row per incident, locked while an alert is raised or cleared. The channel is deliberately not part of the
-- key, so moving between Telegram and Email cannot bypass a cooldown. 0 and '' mean "not personal".
CREATE TABLE alert_incident_state (
    location_code    VARCHAR(8)  NOT NULL,
    metric           VARCHAR(32) NOT NULL,
    user_id          BIGINT      NOT NULL DEFAULT 0,
    crop_code        VARCHAR(32) NOT NULL DEFAULT '',
    rule_id          BIGINT      NOT NULL DEFAULT 0,
    severity_rank    INTEGER     NOT NULL DEFAULT -1,
    last_notified_at TIMESTAMPTZ,
    last_evidence_at TIMESTAMPTZ,
    alert_id         BIGINT REFERENCES weather_alerts(id),
    PRIMARY KEY (location_code, metric, user_id, crop_code, rule_id)
);

-- Deliberately empty. A row may only be added by someone who has validated it against the river's own record.
CREATE TABLE flood_baselines (
    id                       BIGSERIAL PRIMARY KEY,
    location_code            VARCHAR(8)       NOT NULL,
    calendar_month           INTEGER          NOT NULL CHECK (calendar_month BETWEEN 1 AND 12),
    river_name               VARCHAR(150)     NOT NULL,
    segment_lat              DOUBLE PRECISION NOT NULL,
    segment_lng              DOUBLE PRECISION NOT NULL,
    discharge_p90_m3s        DOUBLE PRECISION NOT NULL CHECK (discharge_p90_m3s > 0),
    discharge_p99_m3s        DOUBLE PRECISION NOT NULL,
    min_relative_increase    DOUBLE PRECISION NOT NULL CHECK (min_relative_increase > 0),
    corroborating_rain_7d_mm DOUBLE PRECISION NOT NULL CHECK (corroborating_rain_7d_mm > 0),
    years_of_record          INTEGER          NOT NULL,
    source                   TEXT             NOT NULL,
    validated_by             VARCHAR(150),
    validated_at             TIMESTAMPTZ,
    UNIQUE (location_code, calendar_month),
    CHECK (discharge_p99_m3s > discharge_p90_m3s)
);

ALTER TABLE alert_deliveries
    ADD COLUMN state VARCHAR(16) NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING', 'SENDING'));

ALTER TABLE notification_logs
    ADD COLUMN event_type VARCHAR(40),
    ADD COLUMN user_id    BIGINT,
    ADD COLUMN alert_id   BIGINT;

UPDATE notification_logs l SET user_id = s.user_id
FROM notification_subscriptions s WHERE s.id = l.subscription_id;

-- Connection notices used to be stored as SENT messages. Everything else was written before evidence was kept.
UPDATE notification_logs SET event_type = CASE
    WHEN message LIKE '%alerts connected for location%' OR message LIKE 'បានភ្ជាប់ការព្រមាន%' THEN 'SUBSCRIPTION_CONNECTED'
    ELSE 'LEGACY' END;
CREATE INDEX idx_delivery_log_user ON notification_logs(user_id, sent_at DESC);

-- Withdraw alerts that were raised without stored evidence, floods first. The rows stay for audit.
UPDATE weather_alerts
SET active = FALSE, lifecycle = 'UNVERIFIED', resolved_at = now(),
    resolution_reason = CASE WHEN metric = 'FLOOD' THEN 'LEGACY_UNVERIFIED_FLOOD' ELSE 'LEGACY_NO_EVIDENCE' END
WHERE active;
UPDATE weather_alerts SET lifecycle = 'UNVERIFIED',
    resolution_reason = CASE WHEN metric = 'FLOOD' THEN 'LEGACY_UNVERIFIED_FLOOD' ELSE 'LEGACY_NO_EVIDENCE' END
WHERE lifecycle = 'ACTIVE' AND NOT active;

-- Record every cancelled delivery before removing it from the queue.
INSERT INTO notification_logs(subscription_id, channel, target, message, status, sent_at, error_message, event_type, user_id, alert_id)
SELECT s.id, s.channel, s.target, 'Cancelled: this alert was created without verified evidence.', 'SUPPRESSED', now(),
       a.resolution_reason, 'WEATHER_ALERT_SUPPRESSED', s.user_id, a.id
FROM alert_deliveries d
JOIN weather_alerts a ON a.id = d.alert_id
JOIN notification_subscriptions s ON s.id = d.subscription_id;
DELETE FROM alert_deliveries;

-- Only the four rules seeded by V4. Rules created by people are not touched.
UPDATE alert_rules SET active = FALSE
WHERE user_id IS NULL AND location_code = '12'
  AND (metric, threshold, severity) IN (('TEMP_C', 38.0, 'HIGH'), ('PRECIP_MM', 20.0, 'HIGH'),
                                        ('UV', 9.0, 'MEDIUM'), ('PM25', 55.5, 'HIGH'));
