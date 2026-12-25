-- The administrator who confirmed a payment by hand. Empty when Bakong confirmed it.
ALTER TABLE payment_transactions
    ADD COLUMN confirmed_by BIGINT REFERENCES users(id) ON DELETE SET NULL;
