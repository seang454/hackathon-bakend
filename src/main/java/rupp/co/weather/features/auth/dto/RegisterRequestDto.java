package rupp.co.weather.features.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RegisterRequestDto(
        String email,
        String phone,
        @NotBlank String fullName,
        @NotBlank @Size(min = 10, max = 72) String password,
        String preferredLang,
        String telegramChatId
) {
}
