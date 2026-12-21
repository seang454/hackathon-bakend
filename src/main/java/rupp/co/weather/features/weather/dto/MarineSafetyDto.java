package rupp.co.weather.features.weather.dto;

import tools.jackson.databind.JsonNode;

public record MarineSafetyDto(
        String locationCode,
        String locationNameEn,
        String locationNameKh,
        Double currentWaveHeightM,
        Double maxWaveHeight24hM,
        String safetyStatus,
        String adviceEn,
        String adviceKh,
        JsonNode rawMarine
) {
}
