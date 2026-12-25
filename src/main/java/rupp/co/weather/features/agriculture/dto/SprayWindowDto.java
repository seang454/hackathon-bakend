package rupp.co.weather.features.agriculture.dto;

public record SprayWindowDto(
        String startTime,
        String endTime,
        double avgWindKph,
        double maxGustKph,
        double maxRainProbPct,
        double avgTempC,
        String rating
) {
}
