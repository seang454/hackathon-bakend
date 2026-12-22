package rupp.co.weather.features.weather.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cache.CacheManager;
import org.springframework.http.HttpStatus;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.location.config.DataEfLocationProperties;
import rupp.co.weather.features.location.domain.Province;
import rupp.co.weather.features.location.dto.LocationSearchResultDto;
import rupp.co.weather.features.location.repository.ProvinceRepository;
import rupp.co.weather.features.location.service.LocationService;
import rupp.co.weather.features.weather.client.DataEfClient;
import rupp.co.weather.features.weather.client.OpenMeteoClient;
import rupp.co.weather.features.weather.domain.ForecastSnapshot;
import rupp.co.weather.features.weather.domain.WeatherSnapshot;
import rupp.co.weather.features.weather.dto.ForecastDto;
import rupp.co.weather.features.weather.repository.AqiSnapshotRepository;
import rupp.co.weather.features.weather.repository.ForecastSnapshotRepository;
import rupp.co.weather.features.weather.repository.UvSnapshotRepository;
import rupp.co.weather.features.weather.repository.WeatherSnapshotRepository;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WeatherServiceUnitTest {

    @Mock private DataEfClient dataEfClient;
    @Mock private OpenMeteoClient openMeteoClient;
    @Mock private LocationService locationService;
    @Mock private ProvinceRepository provinceRepository;
    @Mock private WeatherSnapshotRepository weatherRepository;
    @Mock private AqiSnapshotRepository aqiRepository;
    @Mock private UvSnapshotRepository uvRepository;
    @Mock private ForecastSnapshotRepository forecastRepository;
    @Mock private SseBroadcastService sseBroadcastService;
    @Mock private CacheManager cacheManager;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private WeatherService weatherService;

    @BeforeEach
    void setUp() {
        DataEfLocationProperties props = new DataEfLocationProperties();
        props.setRequestDelayMs(0);
        weatherService = new WeatherService(
                dataEfClient, openMeteoClient, props, locationService, provinceRepository,
                weatherRepository, aqiRepository, uvRepository, forecastRepository,
                sseBroadcastService, cacheManager, objectMapper
        );
    }

    @Test
    void getForecast_fallsBackToExistingSnapshotWithStaleTrue_whenOpenMeteoReturnsEmpty() {
        LocationSearchResultDto loc = new LocationSearchResultDto("province", "12", "12", "ភ្នំពេញ", "Phnom Penh", 11.55, 104.93);
        ForecastSnapshot oldSnap = ForecastSnapshot.builder()
                .locationCode("12")
                .lat(11.55)
                .lng(104.93)
                .payloadJson("{\"daily\":{\"time\":[\"2026-12-21\"]}}")
                .fetchedAt(OffsetDateTime.now().minusHours(5))
                .build();

        when(locationService.getByCode("12")).thenReturn(loc);
        when(forecastRepository.findById("12")).thenReturn(Optional.of(oldSnap));
        when(openMeteoClient.getForecastRawJson(anyDouble(), anyDouble())).thenReturn("");

        ForecastDto dto = weatherService.getForecast("12");
        assertTrue(dto.stale());
        assertEquals("Open-Meteo", dto.source());
        verify(forecastRepository, never()).save(any());
    }

    @Test
    void getHistory_throwsBadRequest_whenProvinceCodeNonNumeric() {
        ApiException ex = assertThrows(ApiException.class, () -> weatherService.getHistory("abc", 7));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatus());
    }

    @Test
    void getFloodForecast_throwsBadRequest_whenCoordinatesNull() {
        LocationSearchResultDto loc = new LocationSearchResultDto("village", "12010101", "12", "ភូមិ១", "Phum 1", null, null);
        when(locationService.getByCode("12010101")).thenReturn(loc);

        ApiException ex = assertThrows(ApiException.class, () -> weatherService.getFloodForecast("12010101"));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatus());
    }

    @Test
    void syncAllProvincesWeather_skipsUnchangedAndIsolatesPartialFailures() throws Exception {
        Province p1 = Province.builder().code("01").nameEn("Banteay Meanchey").weatherApiProvince("Banteay Meanchey").build();
        Province p2 = Province.builder().code("12").nameEn("Phnom Penh").weatherApiProvince("Phnom Penh").build();
        when(provinceRepository.findAllByOrderByCodeAsc()).thenReturn(List.of(p1, p2));
        when(provinceRepository.findById("01")).thenReturn(Optional.of(p1));
        when(provinceRepository.findById("12")).thenReturn(Optional.of(p2));

        // Province 01 fails with 500
        when(dataEfClient.getRealtimeWeather("Banteay Meanchey")).thenThrow(new RuntimeException("500 upstream"));
        // Province 12 returns unchanged last_updated
        when(dataEfClient.getRealtimeWeather("Phnom Penh"))
                .thenReturn(objectMapper.readTree("{\"temp_c\":32.5,\"last_updated\":\"2026-12-21 10:00\"}"));
        when(weatherRepository.findTopByProvinceCodeOrderByFetchedAtDesc("12"))
                .thenReturn(Optional.of(WeatherSnapshot.builder().provinceCode("12").lastUpdated("2026-12-21 10:00").build()));

        int updated = weatherService.syncAllProvincesWeather();
        assertEquals(0, updated);
        verify(weatherRepository, never()).save(any());
        verify(sseBroadcastService, never()).broadcast(anyString(), any());
    }

    @Test
    void localEstimateUsesCurrentCambodiaHourAndLocalAirQuality() {
        var loc = new LocationSearchResultDto("commune", "120101", "12", "", "Local", 11.55, 104.93);
        when(locationService.getByCode(loc.code())).thenReturn(loc);
        var root = objectMapper.createObjectNode();
        var hourly = root.putObject("hourly");
        hourly.putArray("time").add(java.time.LocalDateTime.now(ForecastQuality.CAMBODIA)
                .truncatedTo(java.time.temporal.ChronoUnit.HOURS).toString());
        hourly.putArray("temperature_2m").add(32.5);
        hourly.putArray("pm2_5").add(22);
        when(openMeteoClient.getAirQuality(11.55, 104.93)).thenReturn(root);
        when(forecastRepository.findById(loc.code())).thenReturn(Optional.of(ForecastSnapshot.builder()
                .payloadJson(root.toString()).fetchedAt(OffsetDateTime.now()).build()));
        var result = weatherService.getCurrentWeather(loc.code());
        assertEquals("model_grid", result.scope());
        assertEquals(32.5, result.tempC());
        assertEquals(22., result.aqi().pm25());
        verify(weatherRepository, never()).findTopByProvinceCodeOrderByFetchedAtDesc(anyString());
    }

    @Test
    void localOutagePreservesProvinceScope() {
        var loc = new LocationSearchResultDto("commune", "120101", "12", "", "Local", 11.55, 104.93);
        when(locationService.getByCode(loc.code())).thenReturn(loc);
        when(openMeteoClient.getForecastRawJson(11.55, 104.93)).thenThrow(new IllegalStateException());
        when(weatherRepository.findTopByProvinceCodeOrderByFetchedAtDesc("12")).thenReturn(Optional.of(
                WeatherSnapshot.builder().fetchedAt(OffsetDateTime.now().minusHours(3)).tempC(36.).build()));
        var result = weatherService.getCurrentWeather(loc.code());
        assertEquals("province", result.scope());
        assertTrue(result.stale());
    }
}
