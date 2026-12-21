package rupp.co.weather.features.billing.dto;

import java.time.OffsetDateTime;

public record CheckoutResponseDto(
        Long transactionId,
        String planCode,
        double amount,
        String currency,
        String khqrString,
        String md5,
        String status,
        String bakongMode,
        long pollIntervalMs,
        OffsetDateTime expiresAt
) {
}
