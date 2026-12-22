package rupp.co.weather.features.billing.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.*;

class BakongPropertiesTest {
    @Test void simulationIsLimitedToExplicitDevelopmentProfiles() {
        var config = new BakongProperties();
        var env = new MockEnvironment();
        config.setEnvironment(env);
        config.setMockMode(true);
        assertThrows(IllegalStateException.class, config::validateProfile);
        env.setActiveProfiles("dev");
        assertDoesNotThrow(config::validateProfile);
        env.setActiveProfiles("dev", "prod");
        assertThrows(IllegalStateException.class, config::validateProfile);
        config.setMockMode(false);
        config.setTestMode(true);
        assertThrows(IllegalStateException.class, config::validateProfile);
    }
}
