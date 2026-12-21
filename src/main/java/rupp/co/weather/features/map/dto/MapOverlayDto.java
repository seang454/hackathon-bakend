package rupp.co.weather.features.map.dto;

import java.time.OffsetDateTime;

public record MapOverlayDto(
        String provinceCode,
        String provinceNameEn,
        String provinceNameKh,
        String metric,
        Double value,
        String unit,
        String colorLevel,
        String label,
        OffsetDateTime fetchedAt
) {
}
