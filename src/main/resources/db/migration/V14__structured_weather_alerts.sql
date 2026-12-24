-- Structured 3-part weather/agriculture alert fields (happening, impact, solution)
-- plus AI-analyzed flag and per-location/metric/channel anti-spam cooldown table.

ALTER TABLE weather_alerts
    ADD COLUMN IF NOT EXISTS happening_kh TEXT,
    ADD COLUMN IF NOT EXISTS happening_en TEXT,
    ADD COLUMN IF NOT EXISTS impact_kh    TEXT,
    ADD COLUMN IF NOT EXISTS impact_en    TEXT,
    ADD COLUMN IF NOT EXISTS solution_kh  TEXT,
    ADD COLUMN IF NOT EXISTS solution_en  TEXT,
    ADD COLUMN IF NOT EXISTS ai_analyzed  BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE IF NOT EXISTS alert_cooldowns (
    location_code VARCHAR(8)  NOT NULL,
    metric        VARCHAR(32) NOT NULL,
    channel       VARCHAR(16) NOT NULL,
    last_sent_at  TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (location_code, metric, channel)
);

CREATE INDEX IF NOT EXISTS idx_weather_alerts_active_triggered
    ON weather_alerts (active, triggered_at DESC);
