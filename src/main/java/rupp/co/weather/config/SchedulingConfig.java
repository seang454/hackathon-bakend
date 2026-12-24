package rupp.co.weather.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Enables @Scheduled background sync jobs and @Async non-blocking startup tasks.
 */
@Configuration
@org.springframework.context.annotation.Profile("!test")
@EnableScheduling
@EnableAsync
public class SchedulingConfig {
}
