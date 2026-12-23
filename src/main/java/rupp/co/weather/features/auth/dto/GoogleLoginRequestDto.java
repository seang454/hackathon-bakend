package rupp.co.weather.features.auth.dto;

import jakarta.validation.constraints.NotBlank;

public record GoogleLoginRequestDto(
        @NotBlank String credential,
        String locationCode,
        String preferredLang
) {
}
