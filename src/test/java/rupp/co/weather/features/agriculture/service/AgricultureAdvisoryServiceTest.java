package rupp.co.weather.features.agriculture.service;

import org.junit.jupiter.api.Test;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.agriculture.domain.CropProfile;
import rupp.co.weather.features.agriculture.repository.CropProfileRepository;
import rupp.co.weather.features.weather.dto.ForecastDto;
import rupp.co.weather.features.weather.service.WeatherService;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static rupp.co.weather.features.weather.service.ForecastQuality.CAMBODIA;

class AgricultureAdvisoryServiceTest {
    private final WeatherService weather = mock(WeatherService.class);
    private final CropProfileRepository crops = mock(CropProfileRepository.class);
    private final AgricultureAdvisoryService service = new AgricultureAdvisoryService(crops, weather);
    private final ObjectNode root = new ObjectMapper().createObjectNode();
    private final ObjectNode hourly = root.putObject("hourly");
    private final ObjectNode daily = root.putObject("daily");

    AgricultureAdvisoryServiceTest() {
        when(crops.findById("RICE_WET")).thenReturn(Optional.of(CropProfile.builder()
                .code("RICE_WET").maxTempC(35).maxSprayWindKph(12).minSoilMoisture(.28).build()));
        var now = LocalDateTime.now(CAMBODIA).truncatedTo(ChronoUnit.HOURS);
        hourly.putArray("time").add(now.toString()).add(now.plusHours(1).toString()).add(now.plusHours(2).toString());
        hourly.putArray("temperature_2m").add(25).add(25).add(25);
        hourly.putArray("wind_speed_10m").add(6).add(6).add(6);
        hourly.putArray("wind_gusts_10m").add(10).add(10).add(10);
        hourly.putArray("is_day").add(1).add(1).add(1);
        daily.putArray("time").add(now.toLocalDate().toString());
        when(weather.getForecast("12")).thenReturn(forecast(false));
    }

    private ForecastDto forecast(boolean stale) {
        return new ForecastDto("12", "province", "PP", "", 11., 104., "test", OffsetDateTime.now(), stale, root);
    }

    @Test void incompleteDataDoesNotProduceAdvice() {
        var result = service.getAdvisory("12", null);
        assertEquals("INSUFFICIENT_DATA", result.irrigation().action());
        assertTrue(result.bestSprayWindows().isEmpty());
        assertTrue(result.dryingWindows().isEmpty());
        assertTrue(result.fieldRisksEn().isEmpty());
    }

    @Test void eachHourMustPass() {
        hourly.putArray("precipitation_probability").add(0).add(0).add(0);
        assertEquals(1, service.getSprayWindows("12", null).size());
        hourly.putArray("wind_speed_10m").add(6).add(18).add(6);
        assertTrue(service.getSprayWindows("12", null).isEmpty());
        hourly.putArray("wind_speed_10m").add(6).addNull().add(6);
        assertTrue(service.getSprayWindows("12", null).isEmpty());
    }

    private void three(String field, double a, double b, double c) {
        hourly.putArray(field).add(a).add(b).add(c);
    }

    @Test void gustsNightAndStillAirAreNeverOfferedForSpraying() {
        three("precipitation_probability", 0, 0, 0);
        var offered = service.getSprayWindows("12", null);
        assertEquals(1, offered.size());
        assertEquals("WITHIN_LIMITS", offered.getFirst().rating());
        assertEquals(10, offered.getFirst().maxGustKph());

        three("wind_gusts_10m", 10, 35, 10);
        assertTrue(service.getSprayWindows("12", null).isEmpty(), "one gust of 35 km/h");
        three("wind_gusts_10m", 10, 10, 10);
        three("is_day", 1, 1, 0);
        assertTrue(service.getSprayWindows("12", null).isEmpty(), "dark in the last hour");
        three("is_day", 1, 1, 1);
        three("wind_speed_10m", 6, 1, 6);
        assertTrue(service.getSprayWindows("12", null).isEmpty(), "still air");
        three("wind_speed_10m", 6, 6, 6);
        hourly.remove("wind_gusts_10m");
        assertTrue(service.getSprayWindows("12", null).isEmpty(), "gusts unknown");
        three("wind_gusts_10m", 10, 10, 10);
        hourly.remove("is_day");
        assertTrue(service.getSprayWindows("12", null).isEmpty(), "daylight unknown");
    }

    @Test void aRiceFieldIsNeverToldToWaterOrNotToWater() {
        when(crops.findById("CORN")).thenReturn(Optional.of(CropProfile.builder()
                .code("CORN").maxTempC(35).maxSprayWindKph(12).minSoilMoisture(.20).dailyWaterNeedMm(4.8).build()));
        var now = LocalDateTime.now(CAMBODIA).truncatedTo(ChronoUnit.HOURS);
        var time = hourly.putArray("time");
        for (int i = 0; i < 24; i++) time.add(now.plusHours(i).toString());
        daily.putArray("et0_fao_evapotranspiration").add(6);
        for (double rain : new double[]{0, 1}) {
            for (double moisture : new double[]{.05, .45}) {
                var hours = hourly.putArray("precipitation");
                var soil = hourly.putArray("soil_moisture_3_to_9cm");
                for (int i = 0; i < 24; i++) { hours.add(rain); soil.add(moisture); }
                daily.putArray("precipitation_sum").add(rain * 24);
                var rice = service.getAdvisory("12", "RICE_WET");
                assertEquals("CHECK_WATER_LEVEL", rice.irrigation().action());
                assertTrue(rice.experimental() && rice.noticeEn().contains("growth stage") && !rice.noticeKh().isBlank());
                String corn = service.getAdvisory("12", "CORN").irrigation().action();
                assertEquals(rain > 0 ? "SKIP_RAIN_EXPECTED" : moisture < .2 ? "IRRIGATE" : "OK", corn, "wet soil on a hot day is not a reason to water");
            }
        }
    }

    @Test void staleForecastBlocksAllEndpoints() {
        when(weather.getForecast("12")).thenReturn(forecast(true));
        assertThrows(ApiException.class, () -> service.getAdvisory("12", null));
        assertThrows(ApiException.class, () -> service.getSprayWindows("12", null));
        assertThrows(ApiException.class, () -> service.getDryingWindows("12"));
    }
}
