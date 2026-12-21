package rupp.co.weather.features.weather.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import rupp.co.weather.features.weather.dto.CurrentWeatherDto;
import rupp.co.weather.features.weather.dto.ForecastDto;
import rupp.co.weather.features.weather.dto.HealthGuideDto;
import rupp.co.weather.features.weather.dto.MarineSafetyDto;
import rupp.co.weather.features.weather.dto.WeatherHistoryPointDto;
import rupp.co.weather.features.weather.service.WeatherService;
import tools.jackson.databind.JsonNode;

import java.util.List;

@Validated
@RestController
@RequestMapping("/api/v1/weather")
@RequiredArgsConstructor
@Tag(name = "Weather", description = "Real-time province weather, AQI, UV (DataEF) and local forecasts (Open-Meteo)")
public class WeatherController {

    private final WeatherService weatherService;

    @GetMapping("/current")
    @Operation(summary = "Current province-level weather, AQI, and UV (DataEF) for any admin code")
    public CurrentWeatherDto current(@RequestParam @NotBlank String code) {
        return weatherService.getCurrentWeather(code);
    }

    @GetMapping("/forecast")
    @Operation(summary = "Hourly (7d) and daily (7d) weather + farming forecast (Open-Meteo) for any province, district, commune, or village")
    public ForecastDto forecast(@RequestParam @NotBlank String code) {
        return weatherService.getForecast(code);
    }

    @GetMapping("/history")
    @Operation(summary = "Historical weather snapshots stored in PostgreSQL for a province")
    public List<WeatherHistoryPointDto> history(
            @RequestParam @NotBlank String provinceCode,
            @RequestParam(defaultValue = "7") int days
    ) {
        return weatherService.getHistory(provinceCode, days);
    }

    @GetMapping("/health-guide")
    @Operation(summary = "Heatwave, UV, and PM2.5 health & outdoor-work advice in English and Khmer")
    public HealthGuideDto healthGuide(@RequestParam @NotBlank String code) {
        return weatherService.getHealthGuide(code);
    }

    @GetMapping("/marine")
    @Operation(summary = "Coastal wave height & fishing safety (Sihanoukville, Kampot, Kep, Koh Kong)")
    public MarineSafetyDto marine(@RequestParam @NotBlank String code) {
        return weatherService.getMarineSafety(code);
    }

    @GetMapping("/air-quality")
    @Operation(summary = "Local hourly PM2.5, PM10, and UV forecast (Open-Meteo CAMS)")
    public JsonNode localAirQuality(@RequestParam @NotBlank String code) {
        return weatherService.getLocalAirQuality(code);
    }

    @GetMapping("/flood")
    @Operation(summary = "River discharge forecast (Open-Meteo GloFAS) for flood monitoring")
    public JsonNode flood(@RequestParam @NotBlank String code) {
        return weatherService.getFloodForecast(code);
    }
}
