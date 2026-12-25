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
        /** Until when the server keeps this payment open and checks it. */
        OffsetDateTime expiresAt,
        /** Until when a banking app accepts the QR code. */
        OffsetDateTime qrExpiresAt,
        OffsetDateTime createdAt,
        /** BANK_LIMIT when Bakong cannot be asked anymore today, so a person must confirm the payment. Otherwise null. */
        String notice,
        /** Set while a person is asked to look for the money, because Bakong gives no answer. */
        OffsetDateTime buyerPaidAt
) {
}
