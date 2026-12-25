package rupp.co.weather.features.billing.dto;

import java.time.OffsetDateTime;

public record PaymentStatusDto(
        String md5,
        String planCode,
        String status,
        boolean subscriptionActivated,
        OffsetDateTime paidAt,
        OffsetDateTime expiresAt,
        String message,
        /** BANK_LIMIT when Bakong cannot be asked anymore today. Otherwise null. */
        String notice,
        /** Set while a person is asked to look for the money, because Bakong gives no answer. */
        OffsetDateTime buyerPaidAt
) {
}
