package rupp.co.weather.common.cleaning;

import lombok.Builder;

/**
 * Summary of data-cleaning outcomes for a sync run.
 */
@Builder
public record DataQualityReport(
        int provincesSaved,
        int districtsSaved,
        int communesSaved,
        int villagesSaved,
        int duplicatesSkipped,
        int outOfBoundsRejected,
        int orphanCommuneVillages,
        int centroidsComputed,
        long durationMs
) {
}
