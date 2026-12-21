package rupp.co.weather.features.analytics.dto;

import java.time.OffsetDateTime;

public record ProvinceRankingDto(
        int rank,
        String provinceCode,
        String provinceNameEn,
        String provinceNameKh,
        String metric,
        Double value,
        String unit,
        OffsetDateTime fetchedAt
) {
}
