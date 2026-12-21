package rupp.co.weather.features.alerts.dto;

public record FloodRiskDto(
        String locationCode,
        String locationNameEn,
        String locationNameKh,
        Double currentDischargeM3s,
        Double peak7DayDischargeM3s,
        Double total7DayRainMm,
        String riskLevel,
        String adviceEn,
        String adviceKh
) {
}
