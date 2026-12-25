-- Email checks, sign-out from all devices, one-time codes and the Telegram matching code. Everything is additive.

-- NULL means the account is older than email checks, so nobody knows. New accounts start as FALSE.
ALTER TABLE users
    ADD COLUMN email_verified BOOLEAN,
    ADD COLUMN token_version  INTEGER NOT NULL DEFAULT 0;

-- One row per person and purpose. Only a hash of the code is kept.
CREATE TABLE account_codes (
    user_id      BIGINT       NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    purpose      VARCHAR(16)  NOT NULL CHECK (purpose IN ('VERIFY_EMAIL', 'RESET_PASSWORD')),
    code_hash    VARCHAR(255) NOT NULL,
    attempts     INTEGER      NOT NULL DEFAULT 0,
    expires_at   TIMESTAMPTZ  NOT NULL,
    sent_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    window_start TIMESTAMPTZ  NOT NULL DEFAULT now(),
    sends        INTEGER      NOT NULL DEFAULT 1,
    PRIMARY KEY (user_id, purpose)
);

ALTER TABLE telegram_login_sessions ADD COLUMN match_code VARCHAR(8);

-- When a shared job last finished, so that the other server copies know when to refresh what they keep in memory.
ALTER TABLE job_leases ADD COLUMN finished_at TIMESTAMPTZ;
