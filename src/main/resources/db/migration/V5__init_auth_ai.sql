CREATE TABLE users (
    id BIGSERIAL PRIMARY KEY,
    email VARCHAR(150) UNIQUE,
    phone VARCHAR(32) UNIQUE,
    full_name VARCHAR(150) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    role VARCHAR(30) NOT NULL DEFAULT 'ROLE_USER',
    preferred_lang VARCHAR(8) NOT NULL DEFAULT 'km',
    telegram_chat_id VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE favorite_locations (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    location_code VARCHAR(8) NOT NULL,
    label VARCHAR(100) NOT NULL,
    crop_code VARCHAR(32),
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE ai_conversations (
    id BIGSERIAL PRIMARY KEY,
    location_code VARCHAR(8) NOT NULL,
    crop_code VARCHAR(32),
    question TEXT NOT NULL,
    answer TEXT NOT NULL,
    model_used VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_favorites_user ON favorite_locations(user_id);
CREATE INDEX idx_ai_conversations_created ON ai_conversations(created_at DESC);
