package rupp.co.weather.features.weather.dto;

import java.time.OffsetDateTime;

public record CurrentWeatherDto(
        String locationCode,
        String locationLevel,
        String locationNameEn,
        String locationNameKh,
        String provinceCode,
        String source,
        String scope,
        Double tempC,
        Double feelslikeC,
        Integer humidity,
        Double precipMm,
        Double windKph,
        String windDir,
        Double gustKph,
        Double pressureMb,
        Double visKm,
        Integer cloud,
        Double uv,
        Boolean isDay,
        String conditionText,
        String conditionIcon,
        AqiSummary aqi,
        String lastUpdated,
        OffsetDateTime fetchedAt,
        boolean stale
) {
    public record AqiSummary(
            Double pm25,
            Double pm10,
            Double co,
            Double no2,
            Double o3,
            Double so2,
            Integer usEpaIndex,
            Integer gbDefraIndex
    ) {
    }
}
