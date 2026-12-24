package rupp.co.weather;

import org.junit.jupiter.api.Test;
import rupp.co.weather.features.auth.service.TelegramBotLoginService;
import rupp.co.weather.features.weather.controller.DashboardController;
import org.flywaydb.core.Flyway;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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
        "app.telegram.enabled=false",
        "app.storage.minio.enabled=false"
})
class WeatherApplicationTests {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres")
    );

    @Test
    void schemaAndVectorIndex(@Autowired Flyway flyway, @Autowired JdbcTemplate jdbc) {
        flyway.validate();
        assertEquals(0, flyway.info().pending().length);
        assertEquals("vector(768)", jdbc.queryForObject("""
                SELECT format_type(atttypid, atttypmod) FROM pg_attribute
                WHERE attrelid = 'vector_store'::regclass AND attname = 'embedding'
                """, String.class));
        assertTrue(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM pg_indexes WHERE schemaname=current_schema()
                  AND tablename='vector_store' AND indexdef ILIKE '%USING hnsw%vector_cosine_ops%')
                """, Boolean.class));
    }

    @Test
    @Transactional
    void dashboardSeparatesFreshProvinceAndCommuneData(@Autowired DashboardController dashboard,
                                                       @Autowired JdbcTemplate jdbc) {
        jdbc.update("""
                INSERT INTO forecast_snapshots(location_code,payload_json,fetched_at) VALUES
                    ('17','{"daily":{"time":[]}}',now()),
                    ('171002','{"daily":{"time":[]}}',now()),
                    ('171003','{}',now()-interval '3 hours'),
                    ('181002','{}',now())
                """);
        assertEquals("17", dashboard.daily(null).getFirst().code());
        var communes = dashboard.daily("17");
        assertEquals(1, communes.size());
        assertEquals("171002", communes.getFirst().code());
        assertTrue(communes.getFirst().daily().path("time").isArray());
        jdbc.update("""
                INSERT INTO weather_snapshots(province_code,temp_c,fetched_at) VALUES
                    ('17',29,now()), ('17',30,now()), ('18',31,now()-interval '2 hours')
                """);
        jdbc.update("""
                INSERT INTO uv_snapshots(province_code,uv,fetched_at) VALUES
                    ('17',9,now()-interval '2 hours'), ('17',0,now()), ('18',7,now())
                """);
        var readings = dashboard.readings();
        assertEquals(0.0, ((Number) readings.getFirst().get("uv")).doubleValue());
        assertEquals(1, readings.size());
        assertEquals(30.0, ((Number) readings.getFirst().get("temp_c")).doubleValue());
        assertNotNull(dashboard.places().getBody());
    }

    @Test
    void approvedSessionCanOnlyBeClaimedOnce(@Autowired TelegramBotLoginService login,
                                              @Autowired JdbcTemplate jdbc) throws Exception {
        String token = UUID.randomUUID().toString().replace("-", "");
        jdbc.update("""
                INSERT INTO telegram_login_sessions(token, status, jwt_token, expires_at)
                VALUES (?, 'APPROVED', 'test-only', now()+interval '1 minute')
                """, token);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            java.util.concurrent.Callable<Boolean> poll = () -> {
                start.await(5, TimeUnit.SECONDS);
                return "test-only".equals(login.checkStatus(token).get("token"));
            };
            var first = pool.submit(poll);
            var second = pool.submit(poll);
            start.countDown();
            assertNotEquals(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
            assertNull(jdbc.queryForObject("SELECT jwt_token FROM telegram_login_sessions WHERE token=?",
                    String.class, token));
        } finally {
            jdbc.update("DELETE FROM telegram_login_sessions WHERE token=?", token);
        }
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
