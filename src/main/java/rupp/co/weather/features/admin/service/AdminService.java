package rupp.co.weather.features.admin.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import rupp.co.weather.common.resilience.CircuitBreakerRegistry;
import rupp.co.weather.features.admin.dto.RefreshResultDto;
import rupp.co.weather.features.admin.dto.SystemStatusDto;
import rupp.co.weather.features.location.repository.CommuneRepository;
import rupp.co.weather.features.location.repository.DistrictRepository;
import rupp.co.weather.features.location.repository.LocationSyncReportRepository;
import rupp.co.weather.features.location.repository.ProvinceRepository;
import rupp.co.weather.features.location.repository.VillageRepository;
import rupp.co.weather.features.location.service.LocationSyncService;
import rupp.co.weather.features.weather.repository.AqiSnapshotRepository;
import rupp.co.weather.features.weather.repository.ForecastSnapshotRepository;
import rupp.co.weather.features.weather.repository.UvSnapshotRepository;
import rupp.co.weather.features.weather.repository.WeatherSnapshotRepository;
import rupp.co.weather.features.weather.service.SseBroadcastService;
import rupp.co.weather.features.weather.service.WeatherService;

import java.time.OffsetDateTime;

/**
 * Operational visibility (DB counts + DataQualityReport) and manual sync triggers.
 */
@Service
@RequiredArgsConstructor
public class AdminService {

    private final ProvinceRepository provinceRepository;
    private final DistrictRepository districtRepository;
    private final CommuneRepository communeRepository;
    private final VillageRepository villageRepository;
    private final LocationSyncReportRepository syncReportRepository;
    private final WeatherSnapshotRepository weatherRepository;
    private final AqiSnapshotRepository aqiRepository;
    private final UvSnapshotRepository uvRepository;
    private final ForecastSnapshotRepository forecastRepository;
    private final LocationSyncService locationSyncService;
    private final WeatherService weatherService;
    private final SseBroadcastService sseBroadcastService;
    private final CircuitBreakerRegistry circuitBreakerRegistry;

    public SystemStatusDto getSystemStatus() {
        return new SystemStatusDto(
                OffsetDateTime.now(),
                provinceRepository.count(),
                districtRepository.count(),
                communeRepository.count(),
                villageRepository.count(),
                weatherRepository.count(),
                aqiRepository.count(),
                uvRepository.count(),
                forecastRepository.count(),
                sseBroadcastService.activeSubscribers(),
                circuitBreakerRegistry.snapshotStates(),
                syncReportRepository.findTopByOrderBySyncedAtDesc().orElse(null)
        );
    }

    public RefreshResultDto triggerLocationSync() {
        locationSyncService.syncFromDataEfAsync();
        return new RefreshResultDto(
                "location-sync",
                "STARTED",
                0,
                OffsetDateTime.now(),
                "Async DataEF location sync started. Check GET /api/v1/admin/status or /api/v1/locations/sync-report for progress."
        );
    }

    public RefreshResultDto triggerWeatherRefresh() {
        int weather = weatherService.syncAllProvincesWeather();
        int aqi = weatherService.syncAllProvincesAqi();
        int uv = weatherService.syncAllProvincesUv();
        int forecasts = weatherService.syncProvinceForecasts();
        return new RefreshResultDto(
                "weather-refresh",
                "COMPLETED",
                weather + aqi + uv + forecasts,
                OffsetDateTime.now(),
                String.format("Synced weather=%d, aqi=%d, uv=%d, forecasts=%d", weather, aqi, uv, forecasts)
        );
    }
}
