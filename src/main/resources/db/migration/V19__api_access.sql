-- API keys for plans with API access. Everything is additive, and no plan is put on sale here.

ALTER TABLE subscription_plans ADD COLUMN api_daily_limit INTEGER NOT NULL DEFAULT 0;
UPDATE subscription_plans SET api_daily_limit = 1000 WHERE api_access;

-- Only a hash is kept. The prefix lets the owner recognise a key.
CREATE TABLE api_keys (
    id           BIGSERIAL    PRIMARY KEY,
    user_id      BIGINT       NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    name         VARCHAR(60)  NOT NULL,
    key_prefix   VARCHAR(16)  NOT NULL,
    key_hash     VARCHAR(64)  NOT NULL UNIQUE,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_used_at TIMESTAMPTZ,
    revoked_at   TIMESTAMPTZ
);
CREATE INDEX idx_api_keys_user ON api_keys(user_id);

-- Counted per account, so making more keys does not raise the limit.
CREATE TABLE api_usage (
    user_id  BIGINT  NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    day      DATE    NOT NULL,
    requests INTEGER NOT NULL,
    PRIMARY KEY (user_id, day)
);
