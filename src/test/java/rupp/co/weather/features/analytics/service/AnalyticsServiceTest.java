package rupp.co.weather.features.analytics.service;

import org.junit.jupiter.api.Test;
import rupp.co.weather.features.location.domain.Province;
import rupp.co.weather.features.location.dto.LocationSearchResultDto;
import rupp.co.weather.features.location.repository.ProvinceRepository;
import rupp.co.weather.features.location.service.LocationService;
import rupp.co.weather.features.weather.domain.AqiSnapshot;
import rupp.co.weather.features.weather.domain.UvSnapshot;
import rupp.co.weather.features.weather.domain.WeatherSnapshot;
import rupp.co.weather.features.weather.repository.AqiSnapshotRepository;
import rupp.co.weather.features.weather.repository.UvSnapshotRepository;
import rupp.co.weather.features.weather.repository.WeatherSnapshotRepository;
import rupp.co.weather.features.weather.service.WeatherService;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AnalyticsServiceTest {
    private final ProvinceRepository provinces = mock(ProvinceRepository.class);
    private final WeatherSnapshotRepository weather = mock(WeatherSnapshotRepository.class);
    private final AqiSnapshotRepository aqi = mock(AqiSnapshotRepository.class);
    private final UvSnapshotRepository uv = mock(UvSnapshotRepository.class);
    private final LocationService locations = mock(LocationService.class);
    private final WeatherService forecasts = mock(WeatherService.class);
    private final AnalyticsService service = new AnalyticsService(provinces, weather, aqi, uv, locations, forecasts);

    private static JsonNode year(int days, double max, double min, double rain, boolean gapInRain) {
        var daily = new ObjectMapper().createObjectNode();
        var maxima = daily.putArray("temperature_2m_max");
        var minima = daily.putArray("temperature_2m_min");
        var sums = daily.putArray("precipitation_sum");
        for (int i = 0; i < days; i++) {
            maxima.add(max);
            minima.add(min);
            if (gapInRain && i == 100) sums.addNull(); else sums.add(rain);
        }
        var root = new ObjectMapper().createObjectNode();
        root.set("daily", daily);
        return root;
    }

    private void archive(JsonNode answer) {
        var place = mock(LocationSearchResultDto.class);
        when(locations.getByCode("12")).thenReturn(place);
        when(forecasts.getHistoricalArchive(any(), any(), any())).thenReturn(answer);
    }

    @Test void missingArchiveIsNotZero() {
        archive(null);
        var none = service.getHistoricalClimateSummary("12", 2025);
        assertNull(none.avgMaxTempC());
        assertNull(none.avgMinTempC());
        assertNull(none.totalRainfallMm());
        assertNull(none.rainyDaysCount());
    }

    @Test void onlyACompleteYearIsSummarised() {
        archive(year(365, 33, 24, 2, false));
        var full = service.getHistoricalClimateSummary("12", 2025);
        assertEquals(33.0, full.avgMaxTempC());
        assertEquals(24.0, full.avgMinTempC());
        assertEquals(730.0, full.totalRainfallMm());
        assertEquals(365, full.rainyDaysCount());

        assertNull(service.getHistoricalClimateSummary("12", 2024).totalRainfallMm(), "2024 has 366 days");

        archive(year(365, 33, 24, 2, true));
        var gap = service.getHistoricalClimateSummary("12", 2025);
        assertNull(gap.totalRainfallMm());
        assertNull(gap.rainyDaysCount());
        assertEquals(33.0, gap.avgMaxTempC());
    }

    @Test void oldReadingsAreNotRanked() {
        var now = OffsetDateTime.now();
        when(provinces.findAllByOrderByCodeAsc()).thenReturn(List.of(
                Province.builder().code("01").build(), Province.builder().code("02").build(), Province.builder().code("03").build()));
        when(weather.findTopByProvinceCodeOrderByFetchedAtDesc("01")).thenReturn(Optional.of(
                WeatherSnapshot.builder().tempC(41.0).precipMm(90.0).fetchedAt(now.minusHours(5)).build()));
        when(weather.findTopByProvinceCodeOrderByFetchedAtDesc("02")).thenReturn(Optional.of(
                WeatherSnapshot.builder().tempC(30.0).precipMm(1.0).fetchedAt(now.minusMinutes(20)).build()));
        when(weather.findTopByProvinceCodeOrderByFetchedAtDesc("03")).thenReturn(Optional.empty());
        when(aqi.findTopByProvinceCodeOrderByFetchedAtDesc(any())).thenReturn(Optional.of(
                AqiSnapshot.builder().pm25(80.0).fetchedAt(now.minusHours(5)).build()));
        when(uv.findTopByProvinceCodeOrderByFetchedAtDesc(any())).thenReturn(Optional.of(
                UvSnapshot.builder().uv(9.0).fetchedAt(now.minusHours(5)).build()));

        for (String metric : List.of("temp", "rain")) {
            var ranking = service.getProvinceLeaderboard(metric);
            assertEquals(1, ranking.size(), metric);
            assertEquals("02", ranking.getFirst().provinceCode());
            assertEquals(1, ranking.getFirst().rank());
        }
        assertTrue(service.getProvinceLeaderboard("aqi").isEmpty());
        assertTrue(service.getProvinceLeaderboard("uv").isEmpty());
    }
}
