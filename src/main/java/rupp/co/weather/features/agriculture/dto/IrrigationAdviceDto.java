package rupp.co.weather.features.agriculture.dto;

public record IrrigationAdviceDto(
        String action,
        Double todayEt0Mm,
        Double next24hRainMm,
        Double todayRainMm,
        Double rootSoilMoisture,
        String adviceEn,
        String adviceKh
) {
}
