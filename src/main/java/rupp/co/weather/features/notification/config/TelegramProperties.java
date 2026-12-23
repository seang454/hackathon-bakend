package rupp.co.weather.features.notification.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "app.telegram")
public class TelegramProperties {
    private boolean enabled = false;
    private String baseUrl = "https://api.telegram.org";
    private String botToken = "";
    private String botUsername = "CambodiaWeatherAlertBot";
    private String webhookUrl = "https://backend-weather.seang.shop/api/v1/auth/telegram/webhook";
}
