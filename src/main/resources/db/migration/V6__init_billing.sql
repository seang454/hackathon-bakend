CREATE TABLE subscription_plans (
    code VARCHAR(32) PRIMARY KEY,
    name_en VARCHAR(100) NOT NULL,
    name_kh VARCHAR(100) NOT NULL,
    price_usd DOUBLE PRECISION NOT NULL,
    duration_days INT NOT NULL,
    max_favorite_locations INT NOT NULL,
    ai_daily_limit INT NOT NULL,
    api_access BOOLEAN NOT NULL DEFAULT FALSE,
    active BOOLEAN NOT NULL DEFAULT TRUE
);

CREATE TABLE user_subscriptions (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    plan_code VARCHAR(32) NOT NULL REFERENCES subscription_plans(code),
    status VARCHAR(20) NOT NULL,
    starts_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE payment_transactions (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    plan_code VARCHAR(32) NOT NULL REFERENCES subscription_plans(code),
    amount DOUBLE PRECISION NOT NULL,
    currency VARCHAR(8) NOT NULL,
    khqr_string TEXT NOT NULL,
    md5 VARCHAR(64) NOT NULL UNIQUE,
    status VARCHAR(20) NOT NULL,
    bakong_response TEXT,
    created_at TIMESTAMPTZ NOT NULL,
    paid_at TIMESTAMPTZ,
    expires_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_user_subscriptions_user ON user_subscriptions(user_id, expires_at DESC);
CREATE INDEX idx_payment_tx_user ON payment_transactions(user_id, created_at DESC);

INSERT INTO subscription_plans (code, name_en, name_kh, price_usd, duration_days, max_favorite_locations, ai_daily_limit, api_access, active)
VALUES
('FREE', 'Free', 'ឥតគិតថ្លៃ', 0.00, 3650, 2, 5, FALSE, TRUE),
('PRO_FARM', 'Pro / Farm', 'កសិករ Pro', 2.99, 30, 25, 100, FALSE, TRUE),
('BUSINESS', 'Business / Agribusiness', 'អាជីវកម្ម Business', 19.99, 30, 200, 1000, TRUE, TRUE);
