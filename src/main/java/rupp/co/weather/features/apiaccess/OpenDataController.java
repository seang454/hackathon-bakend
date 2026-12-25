package rupp.co.weather.features.apiaccess;

import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import rupp.co.weather.features.location.dto.LocationSearchResultDto;
import rupp.co.weather.features.location.dto.ProvinceDto;
import rupp.co.weather.features.location.service.LocationService;
import rupp.co.weather.features.weather.dto.CurrentWeatherDto;
import rupp.co.weather.features.weather.dto.ForecastDto;
import rupp.co.weather.features.weather.service.WeatherService;

import java.util.List;

/** Read-only data for customers with an API key. */
@Validated
@RestController
@RequestMapping("/api/v1/open")
@RequiredArgsConstructor
@Tag(name = "Open data", description = "Read-only weather and locations. Needs the X-Api-Key header")
public class OpenDataController {

    private final LocationService locations;
    private final WeatherService weather;

    @GetMapping("/provinces")
    public List<ProvinceDto> provinces() {
        return locations.getAllProvinces();
    }

    @GetMapping("/locations/search")
    public List<LocationSearchResultDto> search(@RequestParam("q") @NotBlank String query,
                                                @RequestParam(defaultValue = "20") int limit) {
        return locations.search(query, limit);
    }

    @GetMapping("/locations/{code}")
    public LocationSearchResultDto location(@PathVariable String code) {
        return locations.getByCode(code);
    }

    @GetMapping("/weather/current")
    public CurrentWeatherDto current(@RequestParam @NotBlank String code) {
        return weather.getCurrentWeather(code);
    }

    @GetMapping("/weather/forecast")
    public ForecastDto forecast(@RequestParam @NotBlank String code) {
        return weather.getForecast(code);
    }
}
