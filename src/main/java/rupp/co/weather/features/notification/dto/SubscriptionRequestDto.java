package rupp.co.weather.features.notification.dto;

import jakarta.validation.constraints.NotBlank;

public record SubscriptionRequestDto(
        @NotBlank String locationCode,
        @NotBlank String channel,   // TELEGRAM | EMAIL
        @NotBlank String target,    // Telegram chat_id or email address
        String language             // km | en (defaults to km)
) {
}
