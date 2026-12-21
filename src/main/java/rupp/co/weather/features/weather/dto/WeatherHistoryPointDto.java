package rupp.co.weather.features.weather.dto;

import rupp.co.weather.features.weather.domain.WeatherSnapshot;

import java.time.OffsetDateTime;

public record WeatherHistoryPointDto(
        OffsetDateTime fetchedAt,
        Double tempC,
        Double feelslikeC,
        Integer humidity,
        Double precipMm,
        Double windKph,
        Double uv,
        String conditionText
) {
    public static WeatherHistoryPointDto from(WeatherSnapshot s) {
        return new WeatherHistoryPointDto(
                s.getFetchedAt(),
                s.getTempC(),
                s.getFeelslikeC(),
                s.getHumidity(),
                s.getPrecipMm(),
                s.getWindKph(),
                s.getUv(),
                s.getConditionText()
        );
    }
}
