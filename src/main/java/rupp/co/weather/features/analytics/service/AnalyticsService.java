package rupp.co.weather.features.analytics.service;

import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.analytics.dto.ClimateComparisonDto;
import rupp.co.weather.features.analytics.dto.ProvinceRankingDto;
import rupp.co.weather.features.location.domain.Province;
import rupp.co.weather.features.location.dto.LocationSearchResultDto;
import rupp.co.weather.features.location.repository.ProvinceRepository;
import rupp.co.weather.features.location.service.LocationService;
import rupp.co.weather.features.weather.domain.AqiSnapshot;
import rupp.co.weather.features.weather.domain.UvSnapshot;
import rupp.co.weather.features.weather.domain.WeatherSnapshot;
import rupp.co.weather.features.weather.dto.CurrentWeatherDto;
import rupp.co.weather.features.weather.repository.AqiSnapshotRepository;
import rupp.co.weather.features.weather.repository.UvSnapshotRepository;
import rupp.co.weather.features.weather.repository.WeatherSnapshotRepository;
import rupp.co.weather.features.weather.service.WeatherService;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Provides Cambodia province leaderboards, side-by-side comparisons,
 * and historical climate/drought summaries via Open-Meteo Archive.
 */
@Service
@RequiredArgsConstructor
public class AnalyticsService {

    private final ProvinceRepository provinceRepository;
    private final WeatherSnapshotRepository weatherRepository;
    private final AqiSnapshotRepository aqiRepository;
    private final UvSnapshotRepository uvRepository;
    private final LocationService locationService;
    private final WeatherService weatherService;

    @Cacheable(value = "provinceLeaderboard", key = "#metric == null ? 'temp' : #metric.trim().toLowerCase()")
    public List<ProvinceRankingDto> getProvinceLeaderboard(String metric) {
        String key = metric == null ? "temp" : metric.trim().toLowerCase();
        List<Province> provinces = provinceRepository.findAllByOrderByCodeAsc();

        record RawRow(Province p, Double val, String unit, OffsetDateTime ts) {}
        List<RawRow> rows = new ArrayList<>();

        for (Province p : provinces) {
            switch (key) {
                case "temp", "temperature" -> {
                    WeatherSnapshot w = weatherRepository.findTopByProvinceCodeOrderByFetchedAtDesc(p.getCode()).orElse(null);
                    if (w != null && w.getTempC() != null) {
                        rows.add(new RawRow(p, w.getTempC(), "°C", w.getFetchedAt()));
                    }
                }
                case "rain", "precip" -> {
                    WeatherSnapshot w = weatherRepository.findTopByProvinceCodeOrderByFetchedAtDesc(p.getCode()).orElse(null);
                    if (w != null && w.getPrecipMm() != null) {
                        rows.add(new RawRow(p, w.getPrecipMm(), "mm", w.getFetchedAt()));
                    }
                }
                case "aqi", "pm25" -> {
                    AqiSnapshot a = aqiRepository.findTopByProvinceCodeOrderByFetchedAtDesc(p.getCode()).orElse(null);
                    if (a != null && a.getPm25() != null) {
                        rows.add(new RawRow(p, a.getPm25(), "µg/m³", a.getFetchedAt()));
                    }
                }
                case "uv" -> {
                    UvSnapshot u = uvRepository.findTopByProvinceCodeOrderByFetchedAtDesc(p.getCode()).orElse(null);
                    if (u != null && u.getUv() != null) {
                        rows.add(new RawRow(p, u.getUv(), "UV", u.getFetchedAt()));
                    }
                }
                default -> throw ApiException.badRequest("Metric must be temp, rain, aqi, or uv");
            }
        }

        rows.sort(Comparator.comparing(RawRow::val, Comparator.reverseOrder()));

        List<ProvinceRankingDto> ranked = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            RawRow r = rows.get(i);
            ranked.add(new ProvinceRankingDto(
                    i + 1,
                    r.p().getCode(),
                    r.p().getNameEn(),
                    r.p().getNameKh(),
                    key,
                    r.val(),
                    r.unit(),
                    r.ts()
            ));
        }
        return ranked;
    }

    public List<CurrentWeatherDto> compareLocations(List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            throw ApiException.badRequest("Provide at least one location code to compare");
        }
        List<CurrentWeatherDto> result = new ArrayList<>();
        for (String c : codes.stream().limit(5).toList()) {
            result.add(weatherService.getCurrentWeather(c.trim()));
        }
        return result;
    }

    public ClimateComparisonDto getHistoricalClimateSummary(String code, int year) {
        LocationSearchResultDto loc = locationService.getByCode(code);
        int safeYear = Math.min(LocalDate.now().getYear() - 1, Math.max(1980, year));
        String startDate = safeYear + "-01-01";
        String endDate = safeYear + "-12-31";

        JsonNode archive = weatherService.getHistoricalArchive(loc.code(), startDate, endDate);
        JsonNode daily = archive != null ? archive.get("daily") : null;

        double maxSum = 0;
        int maxCount = 0;
        double minSum = 0;
        int minCount = 0;
        double rainTotal = 0;
        int rainyDays = 0;

        if (daily != null) {
            JsonNode maxArr = daily.get("temperature_2m_max");
            JsonNode minArr = daily.get("temperature_2m_min");
            JsonNode rainArr = daily.get("precipitation_sum");

            if (maxArr != null && maxArr.isArray()) {
                for (JsonNode n : maxArr) {
                    if (n.isNumber()) {
                        maxSum += n.asDouble();
                        maxCount++;
                    }
                }
            }
            if (minArr != null && minArr.isArray()) {
                for (JsonNode n : minArr) {
                    if (n.isNumber()) {
                        minSum += n.asDouble();
                        minCount++;
                    }
                }
            }
            if (rainArr != null && rainArr.isArray()) {
                for (JsonNode n : rainArr) {
                    if (n.isNumber()) {
                        double r = n.asDouble();
                        rainTotal += r;
                        if (r >= 1.0) rainyDays++;
                    }
                }
            }
        }

        double avgMax = maxCount > 0 ? round1(maxSum / maxCount) : 0.0;
        double avgMin = minCount > 0 ? round1(minSum / minCount) : 0.0;
        double totalRain = round1(rainTotal);

        String assessmentEn = totalRain < 1000.0
                ? "Below-average annual rainfall (" + totalRain + " mm) — watch for dry-season irrigation shortages."
                : "Healthy annual rainfall (" + totalRain + " mm across " + rainyDays + " rainy days).";
        String assessmentKh = totalRain < 1000.0
                ? "បរិមាណទឹកភ្លៀងប្រចាំឆ្នាំទាប (" + totalRain + " ម.ម) — គួរប្រុងប្រយ័ត្នការខ្វះទឹកស្រោចស្រព។"
                : "បរិមាណទឹកភ្លៀងប្រចាំឆ្នាំសមស្រប (" + totalRain + " ម.ម ក្នុង " + rainyDays + " ថ្ងៃមានភ្លៀង)។";

        return new ClimateComparisonDto(
                loc.code(),
                loc.nameEn(),
                loc.nameKh(),
                startDate,
                endDate,
                avgMax,
                avgMin,
                totalRain,
                rainyDays,
                assessmentEn,
                assessmentKh
        );
    }

    private double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }
}
