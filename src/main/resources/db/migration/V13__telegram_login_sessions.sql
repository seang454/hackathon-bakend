-- Installations before V13 may already have this table from the startup hook.
CREATE TABLE IF NOT EXISTS telegram_login_sessions (
    token VARCHAR(64) PRIMARY KEY,
    location_code VARCHAR(16),
    preferred_lang VARCHAR(8) NOT NULL DEFAULT 'km',
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    user_id BIGINT,
    full_name VARCHAR(150),
    role VARCHAR(30),
    telegram_chat_id VARCHAR(64),
    jwt_token TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expires_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_telegram_sessions_expiry ON telegram_login_sessions(expires_at);
CREATE INDEX IF NOT EXISTS idx_users_telegram_chat ON users(telegram_chat_id)
    WHERE telegram_chat_id IS NOT NULL;
