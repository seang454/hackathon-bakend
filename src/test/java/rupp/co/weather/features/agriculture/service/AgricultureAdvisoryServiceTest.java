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
        hourly.putArray("wind_speed_10m").add(4).add(4).add(4);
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
        hourly.putArray("wind_speed_10m").add(1).add(18).add(1);
        assertTrue(service.getSprayWindows("12", null).isEmpty());
        hourly.putArray("wind_speed_10m").add(1).addNull().add(1);
        assertTrue(service.getSprayWindows("12", null).isEmpty());
    }

    @Test void staleForecastBlocksAllEndpoints() {
        when(weather.getForecast("12")).thenReturn(forecast(true));
        assertThrows(ApiException.class, () -> service.getAdvisory("12", null));
        assertThrows(ApiException.class, () -> service.getSprayWindows("12", null));
        assertThrows(ApiException.class, () -> service.getDryingWindows("12"));
    }
}
