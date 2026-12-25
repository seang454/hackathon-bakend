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
import java.time.Year;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Provides Cambodia province leaderboards, side-by-side comparisons,
 * and yearly climate summaries via Open-Meteo Archive.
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
                    if (w != null && w.getTempC() != null && recent(w.getFetchedAt())) {
                        rows.add(new RawRow(p, w.getTempC(), "°C", w.getFetchedAt()));
                    }
                }
                case "rain", "precip" -> {
                    WeatherSnapshot w = weatherRepository.findTopByProvinceCodeOrderByFetchedAtDesc(p.getCode()).orElse(null);
                    if (w != null && w.getPrecipMm() != null && recent(w.getFetchedAt())) {
                        rows.add(new RawRow(p, w.getPrecipMm(), "mm", w.getFetchedAt()));
                    }
                }
                case "aqi", "pm25" -> {
                    AqiSnapshot a = aqiRepository.findTopByProvinceCodeOrderByFetchedAtDesc(p.getCode()).orElse(null);
                    if (a != null && a.getPm25() != null && recent(a.getFetchedAt())) {
                        rows.add(new RawRow(p, a.getPm25(), "µg/m³", a.getFetchedAt()));
                    }
                }
                case "uv" -> {
                    UvSnapshot u = uvRepository.findTopByProvinceCodeOrderByFetchedAtDesc(p.getCode()).orElse(null);
                    if (u != null && u.getUv() != null && recent(u.getFetchedAt())) {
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

    /** The same 90 minutes as the dashboard readings. An old reading must not be ranked as if it were current. */
    private static boolean recent(OffsetDateTime fetchedAt) {
        OffsetDateTime now = OffsetDateTime.now();
        return fetchedAt != null && !fetchedAt.isBefore(now.minusMinutes(90)) && !fetchedAt.isAfter(now.plusMinutes(5));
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

        int days = Year.of(safeYear).length();
        List<Double> max = completeYear(daily, "temperature_2m_max", days);
        List<Double> min = completeYear(daily, "temperature_2m_min", days);
        List<Double> rain = completeYear(daily, "precipitation_sum", days);

        return new ClimateComparisonDto(
                loc.code(),
                loc.nameEn(),
                loc.nameKh(),
                startDate,
                endDate,
                max == null ? null : round1(sum(max) / days),
                min == null ? null : round1(sum(min) / days),
                rain == null ? null : round1(sum(rain)),
                rain == null ? null : (int) rain.stream().filter(mm -> mm >= 1.0).count()
        );
    }

    /** All values of the year, or null when a day is missing. A gap must never count as 0. */
    private static List<Double> completeYear(JsonNode daily, String field, int days) {
        JsonNode series = daily == null ? null : daily.get(field);
        if (series == null || !series.isArray() || series.size() != days) return null;
        List<Double> values = new ArrayList<>(days);
        for (JsonNode n : series) {
            if (!n.isNumber()) return null;
            values.add(n.asDouble());
        }
        return values;
    }

    private static double sum(List<Double> values) {
        return values.stream().mapToDouble(Double::doubleValue).sum();
    }

    private double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }
}
