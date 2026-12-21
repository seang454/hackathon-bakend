package rupp.co.weather.features.admin.dto;

import java.time.OffsetDateTime;

public record RefreshResultDto(
        String task,
        String status,
        int itemsUpdated,
        OffsetDateTime timestamp,
        String message
) {
}
