package rupp.co.weather.features.ai.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record AiAskRequestDto(
        @NotBlank String code,
        String crop,
        @NotBlank @Size(max = 1000) String question
) {
}
