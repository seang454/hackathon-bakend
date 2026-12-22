package rupp.co.weather;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import rupp.co.weather.features.alerts.domain.AlertRule;
import rupp.co.weather.features.alerts.domain.WeatherAlert;
import rupp.co.weather.features.alerts.repository.AlertRuleRepository;
import rupp.co.weather.features.alerts.service.AlertDispatch;
import rupp.co.weather.features.alerts.service.AlertService;

import java.time.OffsetDateTime;

import static org.junit.jupiter.api.Assertions.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "spring.profiles.active=test",
        "spring.docker.compose.enabled=false",
        "app.billing.bakong.mock-mode=false",
        "app.billing.bakong.test-mode=false",
        "app.dataef.sync-on-startup=false",
        "app.storage.minio.enabled=false"
})
class WeatherApplicationTests {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres")
    );

    @Test
    void contextLoads() {
    }

    @Test
    @Transactional
    void personalAlertVisibilityCooldownAndQueue(@Autowired AlertRuleRepository rules,
            @Autowired AlertDispatch dispatch, @Autowired AlertService service, @Autowired JdbcTemplate jdbc) {
        for (long owner : new long[]{101, 102}) {
            jdbc.update("""
                    INSERT INTO notification_subscriptions(location_code,channel,target,user_id,created_at)
                    VALUES ('99','EMAIL','test@example.invalid',?,now())
                    """, owner);
        }
        for (long owner : new long[]{101, 102}) {
            var rule = rules.saveAndFlush(AlertRule.builder().locationCode("99").metric("UV")
                    .threshold(8).severity("HIGH").active(true).createdAt(OffsetDateTime.now()).userId(owner).build());
            var alert = WeatherAlert.builder().ruleId(rule.getId()).locationCode("99").metric("UV").severity("HIGH")
                    .active(true).messageEn("test").messageKh("test").triggeredAt(OffsetDateTime.now()).build();
            assertTrue(dispatch.record(alert));
            assertFalse(dispatch.record(alert));
            assertEquals(owner, jdbc.queryForObject("""
                    SELECT s.user_id FROM alert_deliveries d JOIN notification_subscriptions s
                    ON s.id = d.subscription_id WHERE d.alert_id = ?
                    """, Long.class, alert.getId()));
            assertEquals(1, service.listActiveAlerts("99", owner).size());
        }
        assertTrue(service.listActiveAlerts("99", null).isEmpty());
        assertTrue(service.listActiveAlerts(null, 103L).isEmpty());
        assertEquals(1, service.listActiveAlerts("99", 101L).size());
    }
}
