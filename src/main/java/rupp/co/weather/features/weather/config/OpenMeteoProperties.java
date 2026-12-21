package rupp.co.weather.features.weather.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Externalized Open-Meteo base URLs and timezone from application.yaml.
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "app.open-meteo")
public class OpenMeteoProperties {

    private String forecastUrl = "https://api.open-meteo.com";
    private String airQualityUrl = "https://air-quality-api.open-meteo.com";
    private String floodUrl = "https://flood-api.open-meteo.com";
    private String marineUrl = "https://marine-api.open-meteo.com";
    private String archiveUrl = "https://archive-api.open-meteo.com";
    private String timezone = "Asia/Phnom_Penh";
}
