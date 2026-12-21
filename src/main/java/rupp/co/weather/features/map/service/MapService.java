package rupp.co.weather.features.map.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.common.resilience.CircuitBreakerRegistry;
import rupp.co.weather.features.location.config.DataEfLocationProperties;
import rupp.co.weather.features.location.domain.Province;
import rupp.co.weather.features.location.repository.ProvinceRepository;
import rupp.co.weather.features.map.dto.MapOverlayDto;
import rupp.co.weather.features.weather.domain.AqiSnapshot;
import rupp.co.weather.features.weather.domain.UvSnapshot;
import rupp.co.weather.features.weather.domain.WeatherSnapshot;
import rupp.co.weather.features.weather.repository.AqiSnapshotRepository;
import rupp.co.weather.features.weather.repository.UvSnapshotRepository;
import rupp.co.weather.features.weather.repository.WeatherSnapshotRepository;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Serves cached DataEF GeoJSON map boundaries (WGS 84) and live color-coded weather overlays for Leaflet.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MapService {

    private final RestClient dataEfRestClient;
    private final CircuitBreakerRegistry circuitBreakerRegistry;
    private final DataEfLocationProperties properties;
    private final ProvinceRepository provinceRepository;
    private final WeatherSnapshotRepository weatherRepository;
    private final AqiSnapshotRepository aqiRepository;
    private final UvSnapshotRepository uvRepository;

    @Cacheable(value = "geoBoundaries", key = "#root.target.normalizeLevel(#level)")
    public String getBoundariesGeoJson(String level) {
        String normalized = normalizeLevel(level);
        String datasetId = switch (normalized) {
            case "province" -> properties.getDatasets().getProvinceBoundaries();
            case "district" -> properties.getDatasets().getDistrictBoundaries();
            case "commune" -> properties.getDatasets().getCommuneBoundaries();
            default -> throw ApiException.badRequest("Invalid boundary level '" + level + "'. Use: province, district, or commune.");
        };

        log.info("Fetching DataEF GeoJSON boundaries for level={} (dataset={})", normalized, datasetId);
        String body = circuitBreakerRegistry.getOrCreate("dataef").execute(() ->
                dataEfRestClient.get()
                        .uri("/api/v1/public-datasets/{id}/map-data", datasetId)
                        .retrieve()
                        .body(String.class));

        if (body == null || body.isBlank()) {
            throw ApiException.serviceUnavailable("Empty GeoJSON boundary response from DataEF for " + normalized);
        }
        return body;
    }

    public String normalizeLevel(String level) {
        if (level == null) return "";
        return switch (level.toLowerCase().trim()) {
            case "province", "provinces" -> "province";
            case "district", "districts" -> "district";
            case "commune", "communes" -> "commune";
            default -> level.toLowerCase().trim();
        };
    }

    @Cacheable(value = "mapOverlays", key = "#metric == null ? 'temp' : #metric.toLowerCase().trim()")
    public List<MapOverlayDto> getOverlays(String metric) {
        String normalized = metric == null ? "temp" : metric.toLowerCase().trim();
        List<Province> provinces = provinceRepository.findAllByOrderByCodeAsc();
        List<MapOverlayDto> overlays = new ArrayList<>(provinces.size());

        for (Province p : provinces) {
            overlays.add(buildOverlayForProvince(p, normalized));
        }
        return overlays;
    }

    private MapOverlayDto buildOverlayForProvince(Province p, String metric) {
        return switch (metric) {
            case "temp", "temperature" -> {
                WeatherSnapshot w = weatherRepository.findTopByProvinceCodeOrderByFetchedAtDesc(p.getCode()).orElse(null);
                Double val = w != null ? w.getTempC() : null;
                yield new MapOverlayDto(
                        p.getCode(), p.getNameEn(), p.getNameKh(),
                        "temp", val, "°C",
                        tempColorLevel(val),
                        val != null ? val + "°C" : "N/A",
                        w != null ? w.getFetchedAt() : null
                );
            }
            case "rain", "precip" -> {
                WeatherSnapshot w = weatherRepository.findTopByProvinceCodeOrderByFetchedAtDesc(p.getCode()).orElse(null);
                Double val = w != null ? w.getPrecipMm() : null;
                yield new MapOverlayDto(
                        p.getCode(), p.getNameEn(), p.getNameKh(),
                        "rain", val, "mm",
                        rainColorLevel(val),
                        val != null ? val + " mm" : "N/A",
                        w != null ? w.getFetchedAt() : null
                );
            }
            case "aqi", "pm25" -> {
                AqiSnapshot a = aqiRepository.findTopByProvinceCodeOrderByFetchedAtDesc(p.getCode()).orElse(null);
                Double val = a != null ? a.getPm25() : null;
                yield new MapOverlayDto(
                        p.getCode(), p.getNameEn(), p.getNameKh(),
                        "aqi", val, "µg/m³",
                        aqiColorLevel(val),
                        val != null ? "PM2.5 " + val : "N/A",
                        a != null ? a.getFetchedAt() : null
                );
            }
            case "uv" -> {
                UvSnapshot u = uvRepository.findTopByProvinceCodeOrderByFetchedAtDesc(p.getCode()).orElse(null);
                WeatherSnapshot w = u == null ? weatherRepository.findTopByProvinceCodeOrderByFetchedAtDesc(p.getCode()).orElse(null) : null;
                Double val = u != null ? u.getUv() : (w != null ? w.getUv() : null);
                OffsetDateTime ts = u != null ? u.getFetchedAt() : (w != null ? w.getFetchedAt() : null);
                yield new MapOverlayDto(
                        p.getCode(), p.getNameEn(), p.getNameKh(),
                        "uv", val, "UV",
                        uvColorLevel(val),
                        val != null ? "UV " + val : "N/A",
                        ts
                );
            }
            default -> throw ApiException.badRequest("Invalid metric '" + metric + "'. Use: temp, rain, aqi, or uv.");
        };
    }

    private String tempColorLevel(Double tempC) {
        if (tempC == null) return "UNKNOWN";
        if (tempC >= 37.0) return "EXTREME";
        if (tempC >= 33.0) return "HIGH";
        if (tempC >= 27.0) return "MODERATE";
        return "LOW";
    }

    private String rainColorLevel(Double mm) {
        if (mm == null) return "UNKNOWN";
        if (mm >= 20.0) return "EXTREME";
        if (mm >= 5.0) return "HIGH";
        if (mm > 0.0) return "MODERATE";
        return "LOW";
    }

    private String aqiColorLevel(Double pm25) {
        if (pm25 == null) return "UNKNOWN";
        if (pm25 >= 55.5) return "EXTREME";
        if (pm25 >= 35.5) return "HIGH";
        if (pm25 >= 12.1) return "MODERATE";
        return "LOW";
    }

    private String uvColorLevel(Double uv) {
        if (uv == null) return "UNKNOWN";
        if (uv >= 8.0) return "EXTREME";
        if (uv >= 6.0) return "HIGH";
        if (uv >= 3.0) return "MODERATE";
        return "LOW";
    }
}
