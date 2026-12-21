package rupp.co.weather.features.auth.dto;

import jakarta.validation.constraints.NotBlank;

public record FavoriteLocationRequestDto(
        @NotBlank String locationCode,
        @NotBlank String label,
        String cropCode
) {
}
