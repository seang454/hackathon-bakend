package rupp.co.weather.features.analytics.dto;

/** A value is null when the archive has no complete year for it. */
public record ClimateComparisonDto(
        String locationCode,
        String locationNameEn,
        String locationNameKh,
        String startDate,
        String endDate,
        Double avgMaxTempC,
        Double avgMinTempC,
        Double totalRainfallMm,
        Integer rainyDaysCount
) {
}
