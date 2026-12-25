-- Bakong allows 100 requests a day for the whole shop. All running copies of the server share this one row.
CREATE TABLE bakong_budget (
    id            SMALLINT PRIMARY KEY CHECK (id = 1),
    day           DATE NOT NULL,
    used          INTEGER NOT NULL DEFAULT 0,
    last_at       TIMESTAMPTZ,
    blocked_until TIMESTAMPTZ,
    limit_reached BOOLEAN NOT NULL DEFAULT FALSE
);
INSERT INTO bakong_budget (id, day) VALUES (1, CURRENT_DATE);

ALTER TABLE payment_transactions
    ADD COLUMN last_checked_at TIMESTAMPTZ,
    ADD COLUMN check_count INTEGER NOT NULL DEFAULT 0;
