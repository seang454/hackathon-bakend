package rupp.co.weather.features.weather.client;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;
import rupp.co.weather.common.resilience.CircuitBreakerRegistry;
import rupp.co.weather.features.weather.config.OpenMeteoProperties;
import tools.jackson.databind.JsonNode;

import java.net.URI;

/**
 * Calls Open-Meteo APIs (/forecast, /air-quality, /flood, /marine, /archive) by (lat, lng).
 */
@Component
@RequiredArgsConstructor
public class OpenMeteoClient {

    private static final String HOURLY_FIELDS = String.join(",",
            "temperature_2m",
            "apparent_temperature",
            "relative_humidity_2m",
            "precipitation_probability",
            "precipitation",
            "weather_code", "uv_index", "wind_direction_10m", "surface_pressure",
            "visibility", "cloud_cover", "is_day",
            "wind_speed_10m",
            "wind_gusts_10m",
            "soil_temperature_0cm",
            "soil_moisture_0_to_1cm",
            "soil_moisture_3_to_9cm",
            "vapour_pressure_deficit"
    );

    private static final String DAILY_FIELDS = String.join(",",
            "weather_code",
            "temperature_2m_max",
            "temperature_2m_min",
            "precipitation_sum",
            "precipitation_probability_max", "wind_gusts_10m_max",
            "et0_fao_evapotranspiration",
            "uv_index_max",
            "sunrise",
            "sunset",
            "daylight_duration"
    );

    private final RestClient openMeteoRestClient;
    private final OpenMeteoProperties properties;
    private final CircuitBreakerRegistry circuitBreakerRegistry;

    public String getForecastRawJson(double lat, double lng) {
        URI uri = UriComponentsBuilder.fromUriString(properties.getForecastUrl())
                .path("/v1/forecast")
                .queryParam("latitude", lat)
                .queryParam("longitude", lng)
                .queryParam("hourly", HOURLY_FIELDS)
                .queryParam("daily", DAILY_FIELDS)
                .queryParam("timezone", properties.getTimezone())
                .build()
                .encode()
                .toUri();
        return circuitBreakerRegistry.getOrCreate("open-meteo-forecast")
                .execute(() -> openMeteoRestClient.get().uri(uri).retrieve().body(String.class));
    }

    @org.springframework.cache.annotation.Cacheable(value = "airQualityByCode", key = "#lat + '/' + #lng")
    public JsonNode getAirQuality(double lat, double lng) {
        URI uri = UriComponentsBuilder.fromUriString(properties.getAirQualityUrl())
                .path("/v1/air-quality")
                .queryParam("latitude", lat)
                .queryParam("longitude", lng)
                .queryParam("hourly", "pm10,pm2_5,carbon_monoxide,nitrogen_dioxide,ozone,uv_index")
                .queryParam("timezone", properties.getTimezone())
                .build()
                .encode()
                .toUri();
        return circuitBreakerRegistry.getOrCreate("open-meteo-air")
                .execute(() -> openMeteoRestClient.get().uri(uri).retrieve().body(JsonNode.class));
    }

    public JsonNode getFlood(double lat, double lng) {
        URI uri = UriComponentsBuilder.fromUriString(properties.getFloodUrl())
                .path("/v1/flood")
                .queryParam("latitude", lat)
                .queryParam("longitude", lng)
                .queryParam("daily", "river_discharge")
                .queryParam("timezone", properties.getTimezone())
                .build()
                .encode()
                .toUri();
        return circuitBreakerRegistry.getOrCreate("open-meteo-flood")
                .execute(() -> openMeteoRestClient.get().uri(uri).retrieve().body(JsonNode.class));
    }

    public JsonNode getMarine(double lat, double lng) {
        URI uri = UriComponentsBuilder.fromUriString(properties.getMarineUrl())
                .path("/v1/marine")
                .queryParam("latitude", lat)
                .queryParam("longitude", lng)
                .queryParam("hourly", "wave_height")
                .queryParam("timezone", properties.getTimezone())
                .queryParam("forecast_days", 2)
                .build()
                .encode()
                .toUri();
        return circuitBreakerRegistry.getOrCreate("open-meteo-marine")
                .execute(() -> openMeteoRestClient.get().uri(uri).retrieve().body(JsonNode.class));
    }

    public JsonNode getArchive(double lat, double lng, String startDate, String endDate) {
        URI uri = UriComponentsBuilder.fromUriString(properties.getArchiveUrl())
                .path("/v1/archive")
                .queryParam("latitude", lat)
                .queryParam("longitude", lng)
                .queryParam("start_date", startDate)
                .queryParam("end_date", endDate)
                .queryParam("daily", "temperature_2m_max,temperature_2m_min,precipitation_sum")
                .queryParam("timezone", properties.getTimezone())
                .build()
                .encode()
                .toUri();
        return circuitBreakerRegistry.getOrCreate("open-meteo-archive")
                .execute(() -> openMeteoRestClient.get().uri(uri).retrieve().body(JsonNode.class));
    }
}
