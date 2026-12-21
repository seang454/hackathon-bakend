package rupp.co.weather.features.ai.dto;

import java.time.OffsetDateTime;
import java.util.List;

public record AiAskResponseDto(
        String locationCode,
        String locationNameEn,
        String locationNameKh,
        String cropCode,
        String question,
        String answer,
        String modelUsed,
        OffsetDateTime answeredAt,
        List<String> sources
) {
}
