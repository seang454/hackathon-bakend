package rupp.co.weather.features.weather.dto;

import tools.jackson.databind.JsonNode;

import java.time.OffsetDateTime;

public record ForecastDto(
        String locationCode,
        String locationLevel,
        String locationNameEn,
        String locationNameKh,
        Double lat,
        Double lng,
        String source,
        OffsetDateTime fetchedAt,
        boolean stale,
        JsonNode forecast
) {
}
