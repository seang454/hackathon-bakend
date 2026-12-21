package rupp.co.weather.features.ai.dto;

import java.time.OffsetDateTime;

public record AiAskResponseDto(
        String locationCode,
        String locationNameEn,
        String locationNameKh,
        String cropCode,
        String question,
        String answer,
        String modelUsed,
        OffsetDateTime answeredAt
) {
}
