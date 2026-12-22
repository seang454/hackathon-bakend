package rupp.co.weather.features.alerts.service;

import org.junit.jupiter.api.Test;
import rupp.co.weather.features.alerts.domain.AlertRule;
import rupp.co.weather.features.alerts.repository.AlertRuleRepository;
import rupp.co.weather.features.location.dto.LocationSearchResultDto;
import rupp.co.weather.features.location.service.LocationService;
import rupp.co.weather.features.weather.dto.CurrentWeatherDto;
import rupp.co.weather.features.weather.dto.ForecastDto;
import rupp.co.weather.features.weather.service.WeatherService;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static rupp.co.weather.features.weather.service.ForecastQuality.CAMBODIA;

class AlertServiceTest {
    private final WeatherService weather = mock(WeatherService.class);
    private final LocationService locations = mock(LocationService.class);
    private final AlertRuleRepository rules = mock(AlertRuleRepository.class);
    private final AlertDispatch dispatch = mock(AlertDispatch.class);
    private final AlertService service = new AlertService(rules, mock(), locations, weather, dispatch);

    @Test void incompleteOrOutdatedRiverSeriesCannotBecomeLowRisk() {
        when(locations.getByCode("12")).thenReturn(new LocationSearchResultDto("province","12","12","","PP",11.,104.));
        var data = new ObjectMapper().createObjectNode();
        var daily = data.putObject("daily");
        var days = daily.putArray("time");
        var rain = daily.putArray("precipitation_sum");
        var river = daily.putArray("river_discharge");
        for (int i = 0; i < 7; i++) {
            days.add(LocalDate.now(CAMBODIA).plusDays(i).toString());
            rain.add(0);
            if (i < 6) river.add(40);
        }
        when(weather.getForecast("12")).thenReturn(new ForecastDto("12","province","PP","",11.,104.,
                "test", OffsetDateTime.now(), false, data));
        when(weather.getFloodForecast("12")).thenReturn(data);
        assertEquals("UNKNOWN", service.getFloodRisk("12").riskLevel());
        river.add(40);
        assertEquals("LOW", service.getFloodRisk("12").riskLevel());
        rain.set(0, data.numberNode(125));
        assertEquals("HIGH", service.getFloodRisk("12").riskLevel());
        days.remove(0);
        assertEquals("UNKNOWN", service.getFloodRisk("12").riskLevel());
    }

    @Test void noPersonalAlertsFromStaleDataOrRegionalFallback() {
        var current = mock(CurrentWeatherDto.class);
        when(weather.getCurrentWeather("1201")).thenReturn(current);
        when(current.stale()).thenReturn(true, false, false);
        when(current.scope()).thenReturn("province", "model_grid");
        when(current.locationCode()).thenReturn("1201");
        when(current.provinceCode()).thenReturn("12");
        when(current.tempC()).thenReturn(39.);
        when(rules.findByActiveTrueOrderByIdAsc()).thenReturn(List.of(AlertRule.builder().locationCode("1201")
                .id(7L).userId(3L).threshold(35).metric("TEMP_C").build()));
        service.evaluateAllRules();
        service.evaluateAllRules();
        verifyNoInteractions(dispatch);
        when(dispatch.record(any())).thenReturn(true);
        assertEquals(7L, service.evaluateAllRules().getFirst().getRuleId());
    }
}
