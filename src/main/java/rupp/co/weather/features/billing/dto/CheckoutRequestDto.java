package rupp.co.weather.features.billing.dto;

import jakarta.validation.constraints.NotBlank;

public record CheckoutRequestDto(
        @NotBlank String planCode // PRO_FARM | BUSINESS
) {
}
