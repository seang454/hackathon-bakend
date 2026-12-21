ALTER TABLE ai_conversations
    ADD COLUMN user_id BIGINT,
    ADD COLUMN client_key VARCHAR(64);

CREATE INDEX idx_ai_conv_client_created ON ai_conversations(client_key, created_at DESC);
