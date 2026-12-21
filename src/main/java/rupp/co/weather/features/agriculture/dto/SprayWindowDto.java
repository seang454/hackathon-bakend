package rupp.co.weather.features.agriculture.dto;

public record SprayWindowDto(
        String startTime,
        String endTime,
        double avgWindKph,
        double maxRainProbPct,
        double avgTempC,
        String rating
) {
}
