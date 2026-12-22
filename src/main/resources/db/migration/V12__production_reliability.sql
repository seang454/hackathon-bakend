CREATE TABLE ai_usage_reservations (
    id UUID PRIMARY KEY,
    client_key VARCHAR(64) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL DEFAULT now() + interval '5 minutes'
);
CREATE INDEX idx_usage_client_expiry ON ai_usage_reservations(client_key, expires_at);
CREATE INDEX idx_ai_history ON ai_conversations(user_id, created_at DESC);
CREATE INDEX idx_vector_document ON vector_store ((metadata->>'document_id'));
CREATE INDEX idx_delivery_log_time ON notification_logs(sent_at DESC);
CREATE INDEX idx_alert_active_time ON weather_alerts(triggered_at DESC) WHERE active;
CREATE INDEX idx_weather_expiry ON weather_snapshots(fetched_at);
CREATE INDEX idx_air_expiry ON aqi_snapshots(fetched_at);
CREATE INDEX idx_uv_expiry ON uv_snapshots(fetched_at);

CREATE TABLE job_leases (
    job_name TEXT PRIMARY KEY,
    owner UUID NOT NULL,
    until_at TIMESTAMPTZ NOT NULL
);
ALTER TABLE knowledge_documents ADD COLUMN index_version VARCHAR(64),
    ADD COLUMN embedding_model TEXT;
ALTER TABLE payment_transactions ADD COLUMN qr_expires_at TIMESTAMPTZ,
    ADD COLUMN next_check_at TIMESTAMPTZ,
    ADD COLUMN verified_at TIMESTAMPTZ;
CREATE INDEX idx_pending_check ON payment_transactions(next_check_at) WHERE status='PENDING';
