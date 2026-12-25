package rupp.co.weather.features.weather.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import rupp.co.weather.common.cleaning.DataCleaner;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.alerts.safety.AlertSeverityPolicy.UvCategory;
import rupp.co.weather.features.location.config.DataEfLocationProperties;
import rupp.co.weather.features.location.domain.Province;
import rupp.co.weather.features.location.dto.LocationSearchResultDto;
import rupp.co.weather.features.location.repository.ProvinceRepository;
import rupp.co.weather.features.location.service.LocationService;
import rupp.co.weather.features.weather.client.DataEfClient;
import rupp.co.weather.features.weather.client.OpenMeteoClient;
import rupp.co.weather.features.weather.domain.AqiSnapshot;
import rupp.co.weather.features.weather.domain.ForecastSnapshot;
import rupp.co.weather.features.weather.domain.UvSnapshot;
import rupp.co.weather.features.weather.domain.WeatherSnapshot;
import rupp.co.weather.features.weather.dto.CurrentWeatherDto;
import rupp.co.weather.features.weather.dto.ForecastDto;
import rupp.co.weather.features.weather.dto.HealthGuideDto;
import rupp.co.weather.features.weather.dto.MarineSafetyDto;
import rupp.co.weather.features.weather.dto.WeatherHistoryPointDto;
import rupp.co.weather.features.weather.repository.AqiSnapshotRepository;
import rupp.co.weather.features.weather.repository.ForecastSnapshotRepository;
import rupp.co.weather.features.weather.repository.UvSnapshotRepository;
import rupp.co.weather.features.weather.repository.WeatherSnapshotRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Core weather orchestration service: fetches & caches DataEF real-time snapshots
 * and Open-Meteo forecasts, broadcasts SSE updates, and derives health/marine guidance.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WeatherService {

    private static final Duration FORECAST_REFRESH_AFTER = Duration.ofHours(2);

    private final DataEfClient dataEfClient;
    private final OpenMeteoClient openMeteoClient;
    private final DataEfLocationProperties dataEfProperties;
    private final LocationService locationService;
    private final ProvinceRepository provinceRepository;
    private final WeatherSnapshotRepository weatherRepository;
    private final AqiSnapshotRepository aqiRepository;
    private final UvSnapshotRepository uvRepository;
    private final ForecastSnapshotRepository forecastRepository;
    private final SseBroadcastService sseBroadcastService;
    private final CacheManager cacheManager;
    private final ObjectMapper objectMapper;

    private final AtomicBoolean weatherSyncRunning = new AtomicBoolean(false);
    private final AtomicBoolean aqiSyncRunning = new AtomicBoolean(false);
    private final AtomicBoolean uvSyncRunning = new AtomicBoolean(false);
    private final AtomicBoolean forecastSyncRunning = new AtomicBoolean(false);

    // Do not reuse a model hour across the local hour boundary or cache past the freshness cutoff.
    @Cacheable(value = "currentWeather", key = "#code + ':' + T(java.time.Instant).now().getEpochSecond() / 3600L",
            unless = "#result.stale() || #result.fetchedAt().isBefore(T(java.time.OffsetDateTime).now().minusMinutes(90))")
    public CurrentWeatherDto getCurrentWeather(String code) {
        LocationSearchResultDto loc = locationService.getByCode(code);
        String provinceCode = loc.provinceCode();
        if (!loc.code().equals(provinceCode) && loc.lat() != null && loc.lng() != null) {
            try {
                CurrentWeatherDto local = localEstimate(loc, getForecast(code));
                if (local != null) return local;
            } catch (RuntimeException ex) {
                log.warn("Local estimate unavailable for {}; using province data", code);
            }
        }

        WeatherSnapshot snapshot = weatherRepository.findTopByProvinceCodeOrderByFetchedAtDesc(provinceCode)
                .orElseGet(() -> fetchAndSaveProvinceWeather(provinceCode, false));

        if (snapshot == null) {
            throw ApiException.serviceUnavailable("Weather data temporarily unavailable for province " + provinceCode);
        }

        AqiSnapshot aqi = aqiRepository.findTopByProvinceCodeOrderByFetchedAtDesc(provinceCode).orElse(null);
        UvSnapshot uvSnap = uvRepository.findTopByProvinceCodeOrderByFetchedAtDesc(provinceCode).orElse(null);

        if (aqi != null && !ForecastQuality.fresh(aqi.getFetchedAt())) aqi = null;
        if (uvSnap != null && !ForecastQuality.fresh(uvSnap.getFetchedAt())) uvSnap = null;
        Double uvValue = uvSnap != null && uvSnap.getUv() != null ? uvSnap.getUv() : snapshot.getUv();
        // Recently downloaded is not recently observed: the provider's own timestamp must be fresh as well.
        boolean stale = !ForecastQuality.fresh(snapshot.getFetchedAt())
                || !ForecastQuality.fresh(ForecastQuality.providerTime(snapshot.getLastUpdated()));

        CurrentWeatherDto.AqiSummary aqiSummary = aqi == null ? null : new CurrentWeatherDto.AqiSummary(
                aqi.getPm25(), aqi.getPm10(), aqi.getCo(), aqi.getNo2(),
                aqi.getO3(), aqi.getSo2(), aqi.getUsEpaIndex(), aqi.getGbDefraIndex()
        );

        return new CurrentWeatherDto(
                loc.code(),
                loc.level(),
                loc.nameEn(),
                loc.nameKh(),
                provinceCode,
                "DataEF",
                "province",
                snapshot.getTempC(),
                snapshot.getFeelslikeC(),
                snapshot.getHumidity(),
                snapshot.getPrecipMm(),
                snapshot.getWindKph(),
                snapshot.getWindDir(),
                snapshot.getGustKph(),
                snapshot.getPressureMb(),
                snapshot.getVisKm(),
                snapshot.getCloud(),
                uvValue,
                snapshot.getIsDay(),
                snapshot.getConditionText(),
                snapshot.getConditionIcon(),
                aqiSummary,
                snapshot.getLastUpdated(),
                snapshot.getFetchedAt(),
                stale
        );
    }

    private CurrentWeatherDto localEstimate(LocationSearchResultDto loc, ForecastDto forecast) {
        if (!ForecastQuality.usable(forecast)) return null;
        JsonNode hourly = forecast.forecast().path("hourly");
        int index = ForecastQuality.currentHour(hourly);
        if (index < 0) return null;
        java.util.function.Function<String, Double> at = field -> ForecastQuality.value(hourly.get(field), index);
        Double temp = at.apply("temperature_2m");
        if (temp == null) return null;
        Double humidity = at.apply("relative_humidity_2m");
        Double clouds = at.apply("cloud_cover");
        Double visibility = at.apply("visibility");
        Double degrees = at.apply("wind_direction_10m");
        Double day = at.apply("is_day");
        CurrentWeatherDto.AqiSummary air = null;
        try {
            JsonNode aq = openMeteoClient.getAirQuality(loc.lat(), loc.lng()).path("hourly");
            int hour = ForecastQuality.currentHour(aq);
            if (hour >= 0) {
                air = new CurrentWeatherDto.AqiSummary(ForecastQuality.value(aq.get("pm2_5"), hour),
                        ForecastQuality.value(aq.get("pm10"), hour), ForecastQuality.value(aq.get("carbon_monoxide"), hour),
                        ForecastQuality.value(aq.get("nitrogen_dioxide"), hour), ForecastQuality.value(aq.get("ozone"), hour),
                        null, null, null);
            }
        } catch (RuntimeException ex) {
            log.debug("Local air quality unavailable for {}", loc.code());
        }
        return new CurrentWeatherDto(loc.code(), loc.level(), loc.nameEn(), loc.nameKh(), loc.provinceCode(),
                "Open-Meteo", "model_grid", temp, at.apply("apparent_temperature"),
                humidity == null ? null : humidity.intValue(), at.apply("precipitation"), at.apply("wind_speed_10m"),
                degrees == null ? null : Math.round(degrees) + "°", at.apply("wind_gusts_10m"),
                at.apply("surface_pressure"), visibility == null ? null : visibility / 1000,
                clouds == null ? null : clouds.intValue(), at.apply("uv_index"), day == null ? null : day == 1,
                condition(at.apply("weather_code")), null, air, hourly.path("time").path(index).asString(),
                forecast.fetchedAt(), false);
    }

    private String condition(Double code) {
        if (code == null) return null;
        return switch (code.intValue()) {
            case 0 -> "Clear";
            case 1 -> "Mainly clear";
            case 2 -> "Partly cloudy";
            case 3 -> "Overcast";
            case 45, 48 -> "Fog";
            case 51, 53, 55, 56, 57 -> "Drizzle";
            case 61, 63, 65, 66, 67 -> "Rain";
            case 80, 81, 82 -> "Rain showers";
            case 95, 96, 99 -> "Thunderstorm";
            default -> null;
        };
    }

    @Cacheable(value = "forecastByCode", key = "#code + ':' + T(java.time.Instant).now().getEpochSecond() / 3600L",
            unless = "#result.stale() || #result.fetchedAt().isBefore(T(java.time.OffsetDateTime).now().minusMinutes(90))")
    public ForecastDto getForecast(String code) {
        LocationSearchResultDto loc = locationService.getByCode(code);
        requireCoordinates(loc);

        ForecastSnapshot existing = forecastRepository.findById(loc.code()).orElse(null);
        boolean needsRefresh = existing == null
                || !existing.getFetchedAt().atZoneSameInstant(ForecastQuality.CAMBODIA).toLocalDate()
                        .equals(java.time.LocalDate.now(ForecastQuality.CAMBODIA))
                || existing.getFetchedAt().isBefore(OffsetDateTime.now().minus(FORECAST_REFRESH_AFTER));

        ForecastSnapshot active = existing;
        boolean stale = false;

        if (needsRefresh) {
            try {
                String rawJson = openMeteoClient.getForecastRawJson(loc.lat(), loc.lng());
                if (rawJson == null || rawJson.isBlank()) {
                    throw new IllegalStateException("Empty forecast payload from Open-Meteo");
                }
                ForecastQuality.requireForecast(objectMapper.readTree(rawJson));
                active = forecastRepository.save(ForecastSnapshot.builder()
                        .locationCode(loc.code())
                        .lat(loc.lat())
                        .lng(loc.lng())
                        .payloadJson(rawJson)
                        .fetchedAt(OffsetDateTime.now())
                        .build());
            } catch (Exception ex) {
                log.warn("Open-Meteo forecast fetch failed for {} ({}): {}", loc.code(), loc.nameEn(), ex.getMessage());
                if (existing == null) {
                    throw ApiException.serviceUnavailable("Forecast temporarily unavailable for " + loc.nameEn());
                }
                stale = true;
            }
        }

        JsonNode forecastNode = objectMapper.readTree(active.getPayloadJson());
        return new ForecastDto(
                loc.code(),
                loc.level(),
                loc.nameEn(),
                loc.nameKh(),
                loc.lat(),
                loc.lng(),
                "Open-Meteo",
                active.getFetchedAt(),
                stale,
                forecastNode
        );
    }

    public List<WeatherHistoryPointDto> getHistory(String provinceCode, int days) {
        String cleanCode = DataCleaner.padCode(provinceCode, 2);
        if (cleanCode == null || cleanCode.length() != 2) {
            throw ApiException.badRequest("Invalid provinceCode: " + provinceCode);
        }
        int cappedDays = Math.min(90, Math.max(1, days));
        OffsetDateTime after = OffsetDateTime.now().minusDays(cappedDays);
        return weatherRepository.findByProvinceCodeAndFetchedAtAfterOrderByFetchedAtAsc(cleanCode, after)
                .stream()
                .map(WeatherHistoryPointDto::from)
                .toList();
    }

    public HealthGuideDto getHealthGuide(String code) {
        CurrentWeatherDto current = getCurrentWeather(code);
        if (current.stale()) throw ApiException.serviceUnavailable("Current weather is outdated");
        Double feels = current.feelslikeC() != null ? current.feelslikeC() : current.tempC();
        Double uv = current.uv();
        Double pm25 = current.aqi() != null ? current.aqi().pm25() : null;

        List<String> adviceEn = new ArrayList<>();
        List<String> adviceKh = new ArrayList<>();

        String heatLevel = feels == null ? "UNKNOWN" : "NORMAL";
        if (feels != null && feels >= 38.0) {
            heatLevel = "DANGEROUS";
            adviceEn.add("Very hot (" + feels + "°C feels-like): avoid strenuous outdoor farm work between 11:00 and 15:00 and hydrate often.");
            adviceKh.add("អាកាសធាតុក្តៅខ្លាំង (" + feels + "°C)៖ សូមជៀសវាងការងារក្រៅផ្ទះចន្លោះម៉ោង ១១:០០ ដល់ ១៥:០០ និងពិសាទឹកឱ្យបានច្រើន។");
        } else if (feels != null && feels >= 34.0) {
            heatLevel = "CAUTION";
            adviceEn.add("Hot conditions (" + feels + "°C feels-like): take shade breaks and drink plenty of water.");
            adviceKh.add("អាកាសធាតុក្តៅ (" + feels + "°C)៖ សូមសម្រាកក្នុងម្លប់ និងពិសាទឹកឱ្យបានគ្រប់គ្រាន់។");
        }

        String uvLevel = uv == null ? "UNKNOWN" : UvCategory.of(uv).name();
        if (uv != null && uv >= 8.0) {
            adviceEn.add("Very high UV (" + uv + "): wear a hat, long sleeves, and sun protection outdoors.");
            adviceKh.add("កាំរស្មី UV ខ្ពស់ខ្លាំង (" + uv + ")៖ សូមពាក់មួក អាវដៃវែង និងការពារកម្តៅថ្ងៃ។");
        } else if (uv != null && uv >= 6.0) {
            adviceEn.add("High UV (" + uv + "): limit direct midday sun exposure.");
            adviceKh.add("កាំរស្មី UV ខ្ពស់ (" + uv + ")៖ សូមកាត់បន្ថយការត្រូវកម្តៅថ្ងៃពេលថ្ងៃត្រង់។");
        }

        if (feels == null || uv == null || pm25 == null) {
            adviceEn.add("Some measurements are unavailable.");
            adviceKh.add("ទិន្នន័យមួយចំនួនមិនមានទេ។");
        }
        if (adviceEn.isEmpty()) {
            adviceEn.add("Conditions are generally comfortable for outdoor activities and fieldwork.");
            adviceKh.add("អាកាសធាតុល្អប្រសើរសម្រាប់សកម្មភាពក្រៅផ្ទះ និងការងារកសិកម្ម។");
        }

        // PM2.5 health categories are defined for 24-hour averages. One reading gets a number, not a category.
        String aqiLevel = "UNKNOWN";
        if (pm25 != null) {
            adviceEn.add("PM2.5: " + pm25 + " µg/m³ in the latest data. Health categories need a 24-hour average, so none is given.");
            adviceKh.add("PM2.5៖ " + pm25 + " µg/m³ តាមទិន្នន័យចុងក្រោយ។ កម្រិតសុខភាពត្រូវការមធ្យម 24 ម៉ោង ដូច្នេះមិនមានការចាត់ថ្នាក់ទេ។");
        }

        return new HealthGuideDto(
                current.locationCode(),
                current.locationNameEn(),
                current.locationNameKh(),
                feels,
                uv,
                pm25,
                heatLevel,
                uvLevel,
                aqiLevel,
                adviceEn,
                adviceKh
        );
    }

    @Cacheable(value = "marineByCode", key = "#code")
    public MarineSafetyDto getMarineSafety(String code) {
        LocationSearchResultDto loc = locationService.getByCode(code);
        requireCoordinates(loc);
        JsonNode marine = stamped(openMeteoClient.getMarine(loc.lat(), loc.lng()));
        JsonNode hourly = marine == null ? null : marine.path("hourly");
        int start = ForecastQuality.currentHour(hourly);
        Double currentWave = null;
        Double max24h = null;
        if (ForecastQuality.continuous(hourly, start, 24)
                && "m".equals(marine.path("hourly_units").path("wave_height").asString(""))) {
            for (int i = start; i < start + 24; i++) {
                Double wave = ForecastQuality.value(hourly.get("wave_height"), i);
                if (wave == null || wave < 0) {
                    currentWave = null;
                    max24h = null;
                    break;
                }
                if (i == start) currentWave = wave;
                max24h = max24h == null ? wave : Math.max(max24h, wave);
            }
        }
        String status = max24h == null ? "INLAND_OR_UNAVAILABLE"
                : max24h >= 2 ? "DANGEROUS" : max24h >= 1 ? "CAUTION" : "LOW_WAVES";
        String adviceEn = (max24h == null ? "Incomplete wave forecast." : "Estimated peak wave height: " + max24h + " m.")
                + " Wave height alone cannot establish travel safety. Check official marine warnings.";
        String adviceKh = "កម្ពស់រលកតែមួយមុខមិនអាចបញ្ជាក់ពីសុវត្ថិភាពបានទេ។ សូមពិនិត្យការព្រមានផ្លូវការ។";

        return new MarineSafetyDto(
                loc.code(), loc.nameEn(), loc.nameKh(),
                currentWave, max24h, status, adviceEn, adviceKh, marine
        );
    }

    @Cacheable(value = "airQualityByCode", key = "#code")
    public JsonNode getLocalAirQuality(String code) {
        LocationSearchResultDto loc = locationService.getByCode(code);
        requireCoordinates(loc);
        return stamped(openMeteoClient.getAirQuality(loc.lat(), loc.lng()));
    }

    @Cacheable(value = "floodByCode", key = "#code + ':' + T(java.time.Instant).now().getEpochSecond() / 3600L")
    public JsonNode getFloodForecast(String code) {
        LocationSearchResultDto loc = locationService.getByCode(code);
        requireCoordinates(loc);
        return stamped(openMeteoClient.getFlood(loc.lat(), loc.lng()));
    }

    /** Cached payloads carry their download time, so an alert can tell how old they really are. */
    private static JsonNode stamped(JsonNode payload) {
        if (payload instanceof tools.jackson.databind.node.ObjectNode object && !object.has("retrievedAt")) {
            object.put("retrievedAt", OffsetDateTime.now().toString());
        }
        return payload;
    }

    public JsonNode getHistoricalArchive(String code, String startDate, String endDate) {
        LocationSearchResultDto loc = locationService.getByCode(code);
        requireCoordinates(loc);
        return openMeteoClient.getArchive(loc.lat(), loc.lng(), startDate, endDate);
    }

    public int syncAllProvincesWeather() {
        if (!weatherSyncRunning.compareAndSet(false, true)) {
            log.info("Weather sync already in progress — skipping overlapping run.");
            return 0;
        }
        try {
            List<Province> provinces = provinceRepository.findAllByOrderByCodeAsc();
            int saved = 0;
            int unchanged = 0;
            for (Province p : provinces) {
                try {
                    WeatherSnapshot snap = fetchAndSaveProvinceWeather(p.getCode(), true);
                    if (snap != null) {
                        saved++;
                    } else {
                        unchanged++;
                    }
                } catch (Exception ex) {
                    log.warn("Failed DataEF weather sync for {}: {}", p.getNameEn(), ex.getMessage());
                }
                sleepQuietly(dataEfProperties.getRequestDelayMs());
            }
            if (saved > 0) {
                evictWeatherDerivedCaches();
                sseBroadcastService.broadcast("weather-update", Map.of(
                        "type", "weather",
                        "provincesUpdated", saved,
                        "timestamp", OffsetDateTime.now().toString()
                ));
            }
            log.info("Synced DataEF weather: {} updated, {} unchanged (out of {} provinces)", saved, unchanged, provinces.size());
            return saved;
        } finally {
            weatherSyncRunning.set(false);
        }
    }

    public int syncAllProvincesAqi() {
        if (!aqiSyncRunning.compareAndSet(false, true)) {
            log.info("AQI sync already in progress — skipping overlapping run.");
            return 0;
        }
        try {
            List<Province> provinces = provinceRepository.findAllByOrderByCodeAsc();
            int saved = 0;
            int unchanged = 0;
            for (Province p : provinces) {
                try {
                    JsonNode root = dataEfClient.getRealtimeAqi(p.getWeatherApiProvince());
                    JsonNode data = unwrapData(root);
                    if (data != null) {
                        Double pm25 = doubleVal(data, "pm2_5");
                        Double pm10 = doubleVal(data, "pm10");
                        Integer usEpa = intVal(data, "us-epa-index", "us_epa_index");
                        AqiSnapshot latest = aqiRepository.findTopByProvinceCodeOrderByFetchedAtDesc(p.getCode()).orElse(null);
                        if (latest != null && latest.getFetchedAt().isAfter(OffsetDateTime.now().minusHours(1))
                                && Objects.equals(latest.getPm25(), pm25)
                                && Objects.equals(latest.getPm10(), pm10)
                                && Objects.equals(latest.getUsEpaIndex(), usEpa)) {
                            unchanged++;
                        } else {
                            aqiRepository.save(AqiSnapshot.builder()
                                    .provinceCode(p.getCode())
                                    .pm25(pm25)
                                    .pm10(pm10)
                                    .co(doubleVal(data, "co"))
                                    .no2(doubleVal(data, "no2"))
                                    .o3(doubleVal(data, "o3"))
                                    .so2(doubleVal(data, "so2"))
                                    .usEpaIndex(usEpa)
                                    .gbDefraIndex(intVal(data, "gb-defra-index", "gb_defra_index"))
                                    .fetchedAt(OffsetDateTime.now())
                                    .build());
                            saved++;
                        }
                    }
                } catch (Exception ex) {
                    log.warn("Failed DataEF AQI sync for {}: {}", p.getNameEn(), ex.getMessage());
                }
                sleepQuietly(dataEfProperties.getRequestDelayMs());
            }
            if (saved > 0) {
                evictWeatherDerivedCaches();
            }
            log.info("Synced DataEF AQI: {} updated, {} unchanged (out of {} provinces)", saved, unchanged, provinces.size());
            return saved;
        } finally {
            aqiSyncRunning.set(false);
        }
    }

    public int syncAllProvincesUv() {
        if (!uvSyncRunning.compareAndSet(false, true)) {
            log.info("UV sync already in progress — skipping overlapping run.");
            return 0;
        }
        try {
            List<Province> provinces = provinceRepository.findAllByOrderByCodeAsc();
            int saved = 0;
            int unchanged = 0;
            for (Province p : provinces) {
                try {
                    JsonNode root = dataEfClient.getRealtimeUv(p.getWeatherApiProvince());
                    JsonNode data = unwrapData(root);
                    if (data != null) {
                        Double uv = doubleVal(data, "uv");
                        String lastUpdated = textVal(data, "last_updated");
                        UvSnapshot latest = uvRepository.findTopByProvinceCodeOrderByFetchedAtDesc(p.getCode()).orElse(null);
                        boolean sameTimestamp = latest != null && lastUpdated != null && lastUpdated.equals(latest.getLastUpdated());
                        boolean sameValue = latest != null && latest.getFetchedAt().isAfter(OffsetDateTime.now().minusHours(1))
                                && lastUpdated == null && Objects.equals(latest.getUv(), uv);
                        if (sameTimestamp || sameValue) {
                            unchanged++;
                        } else {
                            uvRepository.save(UvSnapshot.builder()
                                    .provinceCode(p.getCode())
                                    .uv(uv)
                                    .lastUpdated(lastUpdated)
                                    .fetchedAt(OffsetDateTime.now())
                                    .build());
                            saved++;
                        }
                    }
                } catch (Exception ex) {
                    log.warn("Failed DataEF UV sync for {}: {}", p.getNameEn(), ex.getMessage());
                }
                sleepQuietly(dataEfProperties.getRequestDelayMs());
            }
            if (saved > 0) {
                evictWeatherDerivedCaches();
            }
            log.info("Synced DataEF UV: {} updated, {} unchanged (out of {} provinces)", saved, unchanged, provinces.size());
            return saved;
        } finally {
            uvSyncRunning.set(false);
        }
    }

    public int syncProvinceForecasts() {
        if (!forecastSyncRunning.compareAndSet(false, true)) {
            log.info("Forecast sync already in progress — skipping overlapping run.");
            return 0;
        }
        try {
            List<Province> provinces = provinceRepository.findAllByOrderByCodeAsc();
            int saved = 0;
            for (Province p : provinces) {
                if (p.getLat() == null || p.getLng() == null) continue;
                try {
                    String rawJson = openMeteoClient.getForecastRawJson(p.getLat(), p.getLng());
                    if (rawJson == null || rawJson.isBlank()) {
                        log.warn("Empty Open-Meteo forecast payload for {} — skipping", p.getNameEn());
                        continue;
                    }
                    ForecastQuality.requireForecast(objectMapper.readTree(rawJson));
                    forecastRepository.save(ForecastSnapshot.builder()
                            .locationCode(p.getCode())
                            .lat(p.getLat())
                            .lng(p.getLng())
                            .payloadJson(rawJson)
                            .fetchedAt(OffsetDateTime.now())
                            .build());
                    saved++;
                } catch (Exception ex) {
                    log.warn("Failed Open-Meteo forecast sync for {}: {}", p.getNameEn(), ex.getMessage());
                }
            }
            evictCache("forecastByCode");
            log.info("Synced Open-Meteo forecasts for {}/{} provinces", saved, provinces.size());
            return saved;
        } finally {
            forecastSyncRunning.set(false);
        }
    }

    public void cleanupOldSnapshots(int retentionDays) {
        OffsetDateTime cutoff = OffsetDateTime.now().minusDays(retentionDays);
        while (weatherRepository.deleteExpiredBatch(cutoff) == 1000) { /* commit each batch */ }
        while (aqiRepository.deleteExpiredBatch(cutoff) == 1000) { /* commit each batch */ }
        while (uvRepository.deleteExpiredBatch(cutoff) == 1000) { /* commit each batch */ }
        log.info("Cleaned weather/AQI/UV snapshots older than {} days", retentionDays);
    }

    private WeatherSnapshot fetchAndSaveProvinceWeather(String provinceCode, boolean skipIfUnchanged) {
        Province province = provinceRepository.findById(provinceCode).orElse(null);
        if (province == null) {
            return null;
        }
        JsonNode root = dataEfClient.getRealtimeWeather(province.getWeatherApiProvince());
        JsonNode data = unwrapData(root);
        if (data == null) {
            return null;
        }
        Double tempC = doubleVal(data, "temp_c");
        String lastUpdated = textVal(data, "last_updated");
        if (tempC == null && lastUpdated == null) {
            log.warn("Ignoring invalid/empty DataEF weather payload for province {}", provinceCode);
            return null;
        }
        if (skipIfUnchanged && lastUpdated != null) {
            WeatherSnapshot latest = weatherRepository.findTopByProvinceCodeOrderByFetchedAtDesc(provinceCode).orElse(null);
            if (latest != null && lastUpdated.equals(latest.getLastUpdated())) {
                return null;
            }
        }
        JsonNode cond = data.has("condition") ? data.get("condition") : null;
        WeatherSnapshot snap = WeatherSnapshot.builder()
                .provinceCode(province.getCode())
                .tempC(tempC)
                .feelslikeC(doubleVal(data, "feelslike_c"))
                .humidity(intVal(data, "humidity"))
                .precipMm(doubleVal(data, "precip_mm"))
                .windKph(doubleVal(data, "wind_kph"))
                .windDir(textVal(data, "wind_dir"))
                .gustKph(doubleVal(data, "gust_kph"))
                .pressureMb(doubleVal(data, "pressure_mb"))
                .visKm(doubleVal(data, "vis_km"))
                .cloud(intVal(data, "cloud"))
                .uv(doubleVal(data, "uv"))
                .isDay(data.has("is_day") ? data.get("is_day").asInt(1) == 1 : null)
                .conditionText(cond != null ? textVal(cond, "text") : null)
                .conditionIcon(cond != null ? textVal(cond, "icon") : null)
                .lastUpdated(lastUpdated)
                .fetchedAt(OffsetDateTime.now())
                .build();
        return weatherRepository.save(snap);
    }

    private void requireCoordinates(LocationSearchResultDto loc) {
        if (loc.lat() == null || loc.lng() == null) {
            throw ApiException.badRequest("Coordinates unavailable for location " + loc.code());
        }
    }

    private JsonNode unwrapData(JsonNode root) {
        if (root == null || root.isNull()) return null;
        if (root.has("data") && root.get("data").isObject()) {
            JsonNode d = root.get("data");
            if (d.has("current") && d.get("current").isObject()) {
                return d.get("current");
            }
            return d;
        }
        if (root.has("current") && root.get("current").isObject()) {
            return root.get("current");
        }
        return root;
    }

    private Double doubleVal(JsonNode node, String... keys) {
        for (String k : keys) {
            if (node.has(k) && node.get(k).isNumber()) {
                return node.get(k).asDouble();
            }
        }
        return null;
    }

    private Integer intVal(JsonNode node, String... keys) {
        for (String k : keys) {
            if (node.has(k) && node.get(k).isNumber()) {
                return node.get(k).asInt();
            }
        }
        return null;
    }

    private String textVal(JsonNode node, String key) {
        if (node.has(key) && !node.get(key).isNull()) {
            return DataCleaner.cleanText(node.get(key).asString());
        }
        return null;
    }

    public void refreshAfterOtherCopy(boolean weather, boolean forecast) {
        evictWeatherDerivedCaches();
        if (forecast) evictCache("forecastByCode");
        if (weather) sseBroadcastService.broadcast("weather-update", Map.of("type", "weather", "timestamp", OffsetDateTime.now().toString()));
    }

    private void evictWeatherDerivedCaches() {
        evictCache("currentWeather");
        evictCache("mapOverlays");
        evictCache("provinceLeaderboard");
    }

    private void evictCache(String name) {
        var cache = cacheManager.getCache(name);
        if (cache != null) {
            cache.clear();
        }
    }

    private void sleepQuietly(long ms) {
        if (ms <= 0) return;
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
