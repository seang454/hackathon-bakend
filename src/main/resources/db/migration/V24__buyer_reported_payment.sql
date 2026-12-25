-- While Bakong gives no answer, a person can look for the money of a buyer who says they have paid.
ALTER TABLE payment_transactions
    ADD COLUMN buyer_paid_at TIMESTAMPTZ,
    ADD COLUMN admin_told_at TIMESTAMPTZ;
