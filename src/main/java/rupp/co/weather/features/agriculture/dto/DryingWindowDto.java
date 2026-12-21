package rupp.co.weather.features.agriculture.dto;

public record DryingWindowDto(
        String date,
        String sunrise,
        String sunset,
        double daylightHours,
        double maxRainProbPct,
        double totalRainMm,
        double avgDaytimeHumidityPct,
        String rating,
        String adviceEn,
        String adviceKh
) {
}
