package rupp.co.weather.features.billing.dto;

import java.time.OffsetDateTime;

public record PaymentStatusDto(
        String md5,
        String planCode,
        String status,
        boolean subscriptionActivated,
        OffsetDateTime paidAt,
        OffsetDateTime expiresAt,
        String message
) {
}
