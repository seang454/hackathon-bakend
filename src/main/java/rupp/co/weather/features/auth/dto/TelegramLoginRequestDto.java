package rupp.co.weather.features.auth.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record TelegramLoginRequestDto(
        @NotNull Long id,
        @JsonProperty("first_name") String firstName,
        @JsonProperty("last_name") String lastName,
        String username,
        @JsonProperty("photo_url") String photoUrl,
        @NotNull @JsonProperty("auth_date") Long authDate,
        @NotBlank String hash,
        String locationCode,
        String preferredLang
) {
}
