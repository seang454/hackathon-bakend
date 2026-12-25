-- Business goes on sale at 10 dollars. Payments already made keep their own amount.
UPDATE subscription_plans SET price_usd = 10.00 WHERE code = 'BUSINESS';
