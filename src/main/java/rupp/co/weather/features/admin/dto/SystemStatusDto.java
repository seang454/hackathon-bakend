package rupp.co.weather.features.admin.dto;

import rupp.co.weather.features.location.domain.LocationSyncReport;

import java.time.OffsetDateTime;
import java.util.Map;

public record SystemStatusDto(
        OffsetDateTime timestamp,
        long provincesCount,
        long districtsCount,
        long communesCount,
        long villagesCount,
        long weatherSnapshotsCount,
        long aqiSnapshotsCount,
        long uvSnapshotsCount,
        long forecastSnapshotsCount,
        int activeSseSubscribers,
        Map<String, String> circuitBreakers,
        LocationSyncReport latestLocationSyncReport
) {
}
