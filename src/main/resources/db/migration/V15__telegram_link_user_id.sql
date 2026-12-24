-- Support linking Telegram to an already signed-in user without switching sessions.

ALTER TABLE telegram_login_sessions
    ADD COLUMN IF NOT EXISTS link_user_id  BIGINT REFERENCES users(id) ON DELETE CASCADE,
    ADD COLUMN IF NOT EXISTS error_message TEXT;
