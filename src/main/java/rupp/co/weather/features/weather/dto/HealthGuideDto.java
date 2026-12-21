package rupp.co.weather.features.weather.dto;

import java.util.List;

public record HealthGuideDto(
        String locationCode,
        String locationNameEn,
        String locationNameKh,
        Double feelslikeC,
        Double uv,
        Double pm25,
        String heatLevel,
        String uvLevel,
        String aqiLevel,
        List<String> adviceEn,
        List<String> adviceKh
) {
}
