package rupp.co.weather.features.notification.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "app.mail")
public class MailNotificationProperties {
    private boolean enabled = false;
    private String fromAddress = "no-reply@cambodia-weather.local";
    private String fromName = "Cambodia Weather & Agriculture";
}
