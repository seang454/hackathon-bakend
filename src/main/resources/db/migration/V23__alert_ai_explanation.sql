-- An optional AI explanation shown below the fixed alert text. Additive: the previous release ignores these columns.
-- PENDING waits for the AI, ASKING was sent to it, READY passed every check, NONE means there will be no explanation.
ALTER TABLE weather_alerts
    ADD COLUMN explanation_state    VARCHAR(8) CHECK (explanation_state IN ('PENDING', 'ASKING', 'READY', 'NONE')),
    ADD COLUMN explanation_en       TEXT,
    ADD COLUMN explanation_kh       TEXT,
    -- Telegram and Email never wait for the AI longer than this.
    ADD COLUMN explanation_due_at   TIMESTAMPTZ,
    -- Also counts the requests made today.
    ADD COLUMN explanation_asked_at TIMESTAMPTZ;

CREATE INDEX idx_alert_explanation_pending ON weather_alerts(id) WHERE explanation_state = 'PENDING';
CREATE INDEX idx_alert_explanation_asked ON weather_alerts(explanation_asked_at) WHERE explanation_asked_at IS NOT NULL;
