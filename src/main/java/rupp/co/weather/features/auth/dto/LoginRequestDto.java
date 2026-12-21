package rupp.co.weather.features.auth.dto;

import jakarta.validation.constraints.NotBlank;

public record LoginRequestDto(
        @NotBlank String identifier, // email or phone
        @NotBlank String password
) {
}
