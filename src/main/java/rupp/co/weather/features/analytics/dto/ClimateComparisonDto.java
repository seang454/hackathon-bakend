package rupp.co.weather.features.analytics.dto;

public record ClimateComparisonDto(
        String locationCode,
        String locationNameEn,
        String locationNameKh,
        String startDate,
        String endDate,
        double avgMaxTempC,
        double avgMinTempC,
        double totalRainfallMm,
        int rainyDaysCount,
        String assessmentEn,
        String assessmentKh
) {
}
