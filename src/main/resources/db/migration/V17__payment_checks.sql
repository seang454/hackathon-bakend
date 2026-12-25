-- The server now checks unfinished payments by itself. Older releases marked payments EXPIRED after 24 hours
-- without asking Bakong a last time, so recent ones are checked once more. Nothing is deleted.
UPDATE payment_transactions SET next_check_at = now()
WHERE status IN ('PENDING', 'EXPIRED') AND next_check_at IS NULL AND created_at > now() - interval '30 days';

CREATE INDEX idx_payment_next_check ON payment_transactions(next_check_at) WHERE status IN ('PENDING', 'EXPIRED');
