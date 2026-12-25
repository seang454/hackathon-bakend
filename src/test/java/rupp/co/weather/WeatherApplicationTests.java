package rupp.co.weather;

import org.junit.jupiter.api.Test;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.config.SharedJobs;
import rupp.co.weather.features.ai.service.AiAdvisorService;
import rupp.co.weather.features.auth.dto.LoginRequestDto;
import rupp.co.weather.features.auth.dto.RegisterRequestDto;
import rupp.co.weather.features.auth.service.AccountMailer;
import rupp.co.weather.features.auth.service.AccountService;
import rupp.co.weather.features.auth.service.AuthService;
import rupp.co.weather.features.auth.service.TelegramBotLoginService;
import rupp.co.weather.features.notification.config.TelegramProperties;
import rupp.co.weather.features.notification.dto.SubscriptionRequestDto;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import rupp.co.weather.features.weather.controller.DashboardController;
import org.flywaydb.core.Flyway;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import rupp.co.weather.features.alerts.domain.AlertRule;
import rupp.co.weather.features.alerts.domain.WeatherAlert;
import rupp.co.weather.features.alerts.repository.AlertRuleRepository;
import rupp.co.weather.features.alerts.service.AlertService;

import rupp.co.weather.features.alerts.repository.WeatherAlertRepository;
import rupp.co.weather.features.alerts.safety.AlertDeliveryPolicy;
import rupp.co.weather.features.alerts.safety.AlertLifecycleService;
import rupp.co.weather.features.alerts.safety.AlertLifecycleService.IncidentKey;
import rupp.co.weather.features.alerts.safety.AlertLifecycleService.Outcome;
import rupp.co.weather.features.alerts.safety.AlertSuppressionReason;
import rupp.co.weather.features.billing.client.BakongClient;
import rupp.co.weather.features.billing.config.BakongProperties;
import rupp.co.weather.features.billing.repository.PaymentTransactionRepository;
import rupp.co.weather.features.billing.repository.SubscriptionPlanRepository;
import rupp.co.weather.features.billing.repository.UserSubscriptionRepository;
import rupp.co.weather.features.billing.service.BillingService;
import rupp.co.weather.features.notification.client.TelegramBotClient;
import rupp.co.weather.features.notification.service.NotificationService;

import org.junit.jupiter.api.AfterEach;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.client.ResourceAccessException;
import javax.sql.DataSource;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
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

    // ------------------------------------------------------------------ payments, with a fake Bakong

    @Autowired PaymentTransactionRepository payments;
    @Autowired UserSubscriptionRepository paidPlans;
    @Autowired SubscriptionPlanRepository plans;
    @Autowired TransactionTemplate transactions;
    private final BakongClient bakong = mock(BakongClient.class);

    private static JsonNode bakongAnswer(String json) {
        return new ObjectMapper().readTree(json);
    }

    private static final JsonNode BANK_PAID = bakongAnswer(
            "{\"responseCode\":0,\"data\":{\"toAccountId\":\"shop@test\",\"currency\":\"USD\",\"amount\":2.99}}");
    private static final JsonNode BANK_NOT_FOUND = bakongAnswer("{\"responseCode\":1,\"errorCode\":1,\"data\":null}");

    private BillingService billing() {
        return billing(null);
    }

    @SuppressWarnings("unchecked")
    private BillingService billing(NotificationService messages) {
        var settings = new BakongProperties();
        settings.setEnabled(true);
        settings.setToken("test-only");
        settings.setAccountId("shop@test");
        settings.setRequestGapSeconds(0);
        ObjectProvider<NotificationService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(messages);
        return new BillingService(plans, paidPlans, payments, bakong, settings, transactions, provider,
                new rupp.co.weather.features.billing.service.BakongBudget(db, settings));
    }

    /** The list answers what the single check would answer, in the shape of Bakong's document. */
    private void bankKnowsLists() {
        when(bakong.checkTransactionsByMd5(any())).thenAnswer(call -> {
            var answer = new ObjectMapper().createObjectNode().put("responseCode", 0);
            var rows = answer.putArray("data");
            for (String md5 : call.<List<String>>getArgument(0)) {
                JsonNode one = bakong.checkTransactionByMd5(md5);
                var row = rows.addObject().put("md5", md5);
                if (one != null && one.path("responseCode").asInt(-1) == 0) row.put("status", "SUCCESS").set("data", one.path("data"));
                else row.put("status", "NOT_FOUND").putNull("data");
            }
            return answer;
        });
    }

    private int requestsUsed() {
        return db.queryForObject("SELECT used FROM bakong_budget", Integer.class);
    }

    private long buyer() {
        return db.queryForObject("INSERT INTO users(email,full_name,password_hash,created_at) VALUES (?,'Test buyer','test-only',now()) RETURNING id",
                Long.class, UUID.randomUUID() + "@example.test");
    }

    private void payment(long user, String md5, String status, String created, String expires, String nextCheck) {
        db.update(("INSERT INTO payment_transactions(user_id,plan_code,amount,currency,khqr_string,md5,status,created_at,expires_at,next_check_at) "
                + "VALUES (?,'PRO_FARM',2.99,'USD','qr',?,?,now()+interval '%s',now()+interval '%s',%s)")
                .formatted(created, expires, nextCheck == null ? "NULL" : "now()+interval '" + nextCheck + "'"), user, md5, status);
    }

    private String paymentStatus(String md5) {
        return db.queryForObject("SELECT status FROM payment_transactions WHERE md5=?", String.class, md5);
    }

    private double paidDays(long user) {
        return db.queryForObject("SELECT extract(epoch FROM max(expires_at)-now())/86400 FROM user_subscriptions WHERE user_id=?",
                Double.class, user);
    }

    @AfterEach void removePayments() {
        db.update("DELETE FROM payment_transactions");
        db.update("UPDATE bakong_budget SET used=0,last_at=NULL,blocked_until=NULL,limit_reached=FALSE");
        db.update("DELETE FROM user_subscriptions");
        db.update("DELETE FROM users WHERE email LIKE '%@example.test'");
    }

    @Test void paidThenClosedThePageStillGetsThePlan() {
        long user = buyer();
        payment(user, "closed", "PENDING", "-5 minutes", "1 day", "-1 minute");
        payment(user, "older-release", "PENDING", "-5 minutes", "1 day", null);
        payment(user, "not-due", "PENDING", "-5 minutes", "1 day", "1 minute");
        when(bakong.checkTransactionByMd5(any())).thenReturn(BANK_NOT_FOUND);
        when(bakong.checkTransactionByMd5("closed")).thenReturn(BANK_PAID);
        assertEquals(3, billing().listPendingPayments(user).size());
        bankKnowsLists();
        billing().checkUnfinishedPayments();
        assertEquals(1, requestsUsed(), "one request for all three");
        assertEquals("PAID", paymentStatus("closed"));
        assertEquals("PENDING", paymentStatus("older-release"));
        assertEquals("PRO_FARM", billing().getEffectivePlan(user).getCode());
        assertEquals(30, paidDays(user), 0.01);
        assertEquals(2, billing().listPendingPayments(user).size());
        billing().checkUnfinishedPayments();
        verify(bakong, times(1)).checkTransactionByMd5("closed");
        verify(bakong, times(1)).checkTransactionByMd5("older-release");
    }

    @Test void aPaymentIsCheckedBeforeItExpiresAndMayArriveLate() {
        long user = buyer();
        payment(user, "last-minute", "PENDING", "-1 day", "-1 second", "-1 minute");
        payment(user, "never-paid", "PENDING", "-1 day", "-1 second", "-1 minute");
        payment(user, "late", "EXPIRED", "-3 days", "-2 days", "-1 minute");
        payment(user, "too-old", "EXPIRED", "-40 days", "-39 days", "-1 minute");
        when(bakong.checkTransactionByMd5(any())).thenReturn(BANK_PAID);
        when(bakong.checkTransactionByMd5("never-paid")).thenReturn(BANK_NOT_FOUND);
        bankKnowsLists();
        billing().checkUnfinishedPayments();
        assertEquals("PAID", paymentStatus("last-minute"));
        assertEquals("EXPIRED", paymentStatus("never-paid"));
        assertEquals("PAID", paymentStatus("late"));
        verify(bakong, never()).checkTransactionByMd5("too-old");
        assertEquals("PAID", billing().verifyPayment(user, "too-old", true).status(), "the buyer can still ask");
    }

    @Test void anUnreachableOrUnclearBakongNeverClosesAPayment() {
        long user = buyer();
        payment(user, "outage", "PENDING", "-1 day", "-1 second", "-1 minute");
        when(bakong.checkTransactionByMd5("outage")).thenThrow(new ResourceAccessException("down"))
                .thenReturn(null).thenReturn(bakongAnswer("{\"responseCode\":1,\"errorCode\":6}")).thenReturn(BANK_PAID);
        for (int i = 0; i < 3; i++) {
            billing().checkUnfinishedPayments();
            assertEquals("PENDING", paymentStatus("outage"));
            db.update("UPDATE payment_transactions SET next_check_at=now()-interval '1 second'");
            db.update("UPDATE bakong_budget SET blocked_until=NULL");
        }
        billing().checkUnfinishedPayments();
        assertEquals("PAID", paymentStatus("outage"));
    }

    @Test void aPaymentWithOtherDetailsGivesNoPlanAndStaysOpen() {
        long user = buyer();
        payment(user, "mismatch", "PENDING", "-1 day", "-1 second", "-1 minute");
        when(bakong.checkTransactionByMd5("mismatch")).thenReturn(bakongAnswer(
                "{\"responseCode\":0,\"data\":{\"toAccountId\":\"other@test\",\"currency\":\"USD\",\"amount\":2.99}}"));
        billing().checkUnfinishedPayments();
        assertEquals("PENDING", paymentStatus("mismatch"));
        assertNull(billing().getActiveSubscription(user));
    }

    @Test void cancellingClosesAnUnpaidPaymentButNeverLosesMoney() {
        long user = buyer(), other = buyer();
        payment(user, "unwanted", "PENDING", "-10 minutes", "1 day", null);
        payment(user, "already-paid", "PENDING", "-10 minutes", "1 day", "1 minute");
        payment(user, "bank-down", "PENDING", "-10 minutes", "1 day", "1 minute");
        payment(user, "mismatch", "PENDING", "-10 minutes", "1 day", "1 minute");
        when(bakong.checkTransactionByMd5("unwanted")).thenReturn(BANK_NOT_FOUND).thenReturn(BANK_PAID);
        when(bakong.checkTransactionByMd5("already-paid")).thenReturn(BANK_PAID);
        when(bakong.checkTransactionByMd5("bank-down")).thenThrow(new ResourceAccessException("down"));
        when(bakong.checkTransactionByMd5("mismatch")).thenReturn(bakongAnswer(
                "{\"responseCode\":0,\"data\":{\"toAccountId\":\"other@test\",\"currency\":\"USD\",\"amount\":2.99}}"));

        assertEquals(404, assertThrows(ApiException.class, () -> billing().cancelPayment(other, "unwanted")).getStatus().value());
        assertEquals("PENDING", paymentStatus("unwanted"), "only the buyer can cancel");

        assertFalse(billing().cancelPayment(user, "unwanted").subscriptionActivated());
        assertEquals("EXPIRED", paymentStatus("unwanted"));
        assertEquals("EXPIRED", billing().cancelPayment(user, "bank-down").status());
        db.update("UPDATE bakong_budget SET blocked_until=NULL");
        assertEquals("FAILED", billing().cancelPayment(user, "mismatch").status());
        assertEquals("PENDING", paymentStatus("mismatch"), "a person must look at this one");
        assertNull(billing().getActiveSubscription(user));
        assertTrue(billing().cancelPayment(user, "already-paid").subscriptionActivated());
        assertEquals("PAID", billing().cancelPayment(user, "already-paid").status(), "a paid one stays paid");
        assertEquals(30, paidDays(user), 0.01);
        assertEquals(1, billing().listPendingPayments(user).size());

        // The money arrives after the buyer cancelled.
        db.update("UPDATE payment_transactions SET next_check_at=next_check_at-interval '2 minutes' WHERE md5='unwanted'");
        billing().checkUnfinishedPayments();
        assertEquals("PAID", paymentStatus("unwanted"));
        assertEquals(60, paidDays(user), 0.01);
    }

    /** 25 December 2026: the page asked Bakong every 3 seconds, used up the day, and a paid plan did not start. */
    @Test void thePageDoesNotUseUpTheDayAndALimitOnlyDelaysThePlan() {
        long user = buyer();
        payment(user, "watched", "PENDING", "0 seconds", "1 day", "15 seconds");
        when(bakong.checkTransactionByMd5("watched")).thenReturn(bakongAnswer(
                "{\"responseCode\":1,\"responseMessage\":\"Daily request limit of 100 exceeded. Please try again tomorrow.\"}")).thenReturn(BANK_PAID);
        var billing = billing();
        for (int i = 0; i < 50; i++) assertNull(billing.verifyPayment(user, "watched", false).notice());
        verify(bakong, never()).checkTransactionByMd5(any());

        for (int i = 0; i < 5; i++) {
            var status = billing.verifyPayment(user, "watched", true);
            assertEquals("PENDING", status.status());
            assertEquals("BANK_LIMIT", status.notice());
            assertFalse(status.message().contains("limit"), "Bakong's own text is not shown");
        }
        billing.checkUnfinishedPayments();
        verify(bakong, times(1)).checkTransactionByMd5("watched");

        // An hour later the limit is over. The buyer has closed the page.
        db.update("UPDATE bakong_budget SET blocked_until=now()-interval '1 second'");
        billing.checkUnfinishedPayments();
        assertEquals("PAID", paymentStatus("watched"));
        assertEquals("PRO_FARM", billing.getEffectivePlan(user).getCode());
    }

    @Test void theLastRequestsOfTheDayAreKeptForBuyersWhoSayTheyPaid() {
        long user = buyer();
        payment(user, "one", "PENDING", "-1 minute", "1 day", "-1 minute");
        when(bakong.checkTransactionByMd5("one")).thenReturn(BANK_NOT_FOUND);
        db.update("UPDATE bakong_budget SET day=?,used=80", LocalDate.now(java.time.ZoneId.of("Asia/Phnom_Penh")));
        billing().checkUnfinishedPayments();
        verify(bakong, never()).checkTransactionByMd5(any());
        for (int i = 0; i < 3; i++) billing().verifyPayment(user, "one", true);
        verify(bakong, times(1)).checkTransactionByMd5("one");
        db.update("UPDATE bakong_budget SET used=100");
        db.update("UPDATE payment_transactions SET last_checked_at=now()-interval '1 hour'");
        assertEquals("BANK_LIMIT", billing().verifyPayment(user, "one", true).notice());
        verify(bakong, times(1)).checkTransactionByMd5("one");
        db.update("UPDATE bakong_budget SET day=day-1");
        assertNull(billing().verifyPayment(user, "one", true).notice());
        assertEquals(1, requestsUsed(), "a new day starts from zero");
    }

    private static final JsonNode BANK_LIMIT = bakongAnswer(
            "{\"responseCode\":1,\"responseMessage\":\"Daily request limit of 100 exceeded. Please try again tomorrow.\"}");
    private static final rupp.co.weather.features.billing.dto.CheckoutRequestDto PRO =
            new rupp.co.weather.features.billing.dto.CheckoutRequestDto("PRO_FARM");

    private void bakongIsBlocked() {
        db.update("UPDATE bakong_budget SET limit_reached=TRUE,blocked_until=now()+interval '1 hour'");
    }

    private void thePauseIsOver() {
        db.update("UPDATE bakong_budget SET blocked_until=now()-interval '1 second'");
        db.update("UPDATE payment_transactions SET last_checked_at=now()-interval '1 hour',next_check_at=now()-interval '1 second'");
    }

    private void qrCodes(String... md5) {
        when(bakong.generateKhqr(anyDouble(), any(), any(), any(), any())).thenReturn("qr");
        when(bakong.md5Hex("qr")).thenReturn(md5[0], java.util.Arrays.copyOfRange(md5, 1, md5.length));
    }

    /** 25 December 2026: nobody could buy a plan for the rest of the day. */
    @Test void aBuyerCanStillPayWhileBakongIsBlocked() {
        long user = buyer();
        qrCodes("first", "second", "third", "tomorrow");
        payment(user, "waiting", "PENDING", "-1 minute", "1 day", "1 day");
        assertNull(billing().listPendingPayments(user).getFirst().notice());
        bakongIsBlocked();
        assertEquals("BANK_LIMIT", billing().listPendingPayments(user).getFirst().notice());

        var checkout = billing().createKhqrCheckout(user, PRO);
        assertEquals(List.of("first", "qr", "BANK_LIMIT"), List.of(checkout.md5(), checkout.khqrString(), checkout.notice()));
        assertNull(checkout.buyerPaidAt());
        verify(bakong, never()).checkTransactionByMd5(any());

        // The pause is over, but Bakong still says no. One request is enough to find out.
        thePauseIsOver();
        when(bakong.checkTransactionByMd5(any())).thenReturn(BANK_LIMIT);
        assertEquals("BANK_LIMIT", billing().createKhqrCheckout(user, PRO).notice());
        assertEquals("BANK_LIMIT", billing().createKhqrCheckout(user, PRO).notice());
        verify(bakong, times(1)).checkTransactionByMd5(any());

        // The next day it answers again.
        thePauseIsOver();
        when(bakong.checkTransactionByMd5("tomorrow")).thenReturn(BANK_NOT_FOUND);
        assertNull(billing().createKhqrCheckout(user, PRO).notice());
        assertNull(billing().getActiveSubscription(user));
    }

    private long paymentId(String md5) {
        return db.queryForObject("SELECT id FROM payment_transactions WHERE md5=?", Long.class, md5);
    }

    private static boolean ask(NotificationService messages, long payment) {
        return messages.notifyPaymentToCheck(org.mockito.ArgumentMatchers.eq(payment), any(), any(), any(), any(), any(), any());
    }

    @Test void whileBakongIsBlockedAPersonIsAskedOnceToLookForTheMoney() throws Exception {
        long user = buyer();
        payment(user, "money", "PENDING", "-10 minutes", "1 day", "1 hour");
        when(bakong.checkTransactionByMd5("money")).thenReturn(BANK_NOT_FOUND);
        var messages = mock(NotificationService.class);
        var billing = billing(messages);
        assertNull(billing.verifyPayment(user, "money", true).buyerPaidAt(), "Bakong answered, so nobody has to look");

        bakongIsBlocked();
        assertNull(billing.verifyPayment(user, "money", false).buyerPaidAt(), "the open page asks by itself, the buyer said nothing");
        var said = billing.verifyPayment(user, "money", true);
        assertNotNull(said.buyerPaidAt());
        assertEquals("PENDING", said.status());
        assertEquals(said.buyerPaidAt(), billing.verifyPayment(user, "money", true).buyerPaidAt(), "only the first press counts");
        assertEquals(said.buyerPaidAt(), billing.listPendingPayments(user).getFirst().buyerPaidAt());
        assertNull(billing.getActiveSubscription(user), "the buyer's word never starts a plan");

        // Nobody could be reached at first. Later several servers try at the same moment.
        billing.tellAdministrators();
        when(ask(messages, paymentId("money"))).thenReturn(true);
        clearInvocations(messages);
        try (var pool = Executors.newFixedThreadPool(4)) {
            List<Future<?>> runs = new ArrayList<>();
            for (int i = 0; i < 4; i++) runs.add(pool.submit(billing::tellAdministrators));
            for (var run : runs) run.get(20, TimeUnit.SECONDS);
        }
        billing.tellAdministrators();
        verify(messages, times(1)).notifyPaymentToCheck(org.mockito.ArgumentMatchers.eq(paymentId("money")), org.mockito.ArgumentMatchers.eq(user),
                org.mockito.ArgumentMatchers.eq("Pro / Farm"), org.mockito.ArgumentMatchers.eq("កសិករ Pro"),
                org.mockito.ArgumentMatchers.eq("2.99 USD"), any(), org.mockito.ArgumentMatchers.eq(said.buyerPaidAt()));
        verifyNoMoreInteractions(messages);
        verify(bakong, times(1)).checkTransactionByMd5("money");
    }

    @Test void aShortInterruptionOfBakongTellsNobody() {
        long user = buyer();
        payment(user, "outage", "PENDING", "-10 minutes", "1 day", "1 hour");
        when(bakong.checkTransactionByMd5("outage")).thenThrow(new ResourceAccessException("down")).thenReturn(BANK_NOT_FOUND)
                .thenThrow(new ResourceAccessException("down again"));
        var messages = mock(NotificationService.class);
        when(ask(messages, paymentId("outage"))).thenReturn(true);
        var billing = billing(messages);
        assertNotNull(billing.verifyPayment(user, "outage", true).buyerPaidAt());
        billing.tellAdministrators();
        thePauseIsOver();
        billing.checkUnfinishedPayments();
        assertNull(billing.verifyPayment(user, "outage", false).buyerPaidAt(), "Bakong answered that nothing was paid");
        verifyNoInteractions(messages);

        // This time it stays away.
        thePauseIsOver();
        assertNotNull(billing.verifyPayment(user, "outage", true).buyerPaidAt());
        billing.tellAdministrators();
        verifyNoInteractions(messages);
        db.update("UPDATE payment_transactions SET buyer_paid_at=now()-interval '4 minutes'");
        billing.tellAdministrators();
        ask(verify(messages, times(1)), paymentId("outage"));
    }

    @Test void oneBuyerCannotFillThePhonesOfTheAdministrators() {
        long busy = buyer(), other = buyer();
        for (int i = 0; i < 5; i++) payment(busy, "busy" + i, "PENDING", "-10 minutes", "1 day", "1 hour");
        payment(other, "other", "PENDING", "-10 minutes", "1 day", "1 hour");
        bakongIsBlocked();
        var messages = mock(NotificationService.class);
        when(messages.notifyPaymentToCheck(org.mockito.ArgumentMatchers.anyLong(), any(), any(), any(), any(), any(), any())).thenReturn(true);
        var billing = billing(messages);
        for (int i = 0; i < 5; i++) billing.verifyPayment(busy, "busy" + i, true);
        billing.verifyPayment(other, "other", true);
        for (int i = 0; i < 3; i++) billing.tellAdministrators();
        verify(messages, times(3)).notifyPaymentToCheck(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.eq(busy), any(), any(), any(), any(), any());
        ask(verify(messages, times(1)), paymentId("other"));
    }

    @Test void aPaymentThatIsLookedForIsShownAgainInsteadOfASecondOne() {
        long user = buyer();
        qrCodes("one", "two", "three", "four");
        bakongIsBlocked();
        var billing = billing();
        billing.createKhqrCheckout(user, PRO);
        billing.verifyPayment(user, "one", true);
        var again = billing.createKhqrCheckout(user, PRO);
        assertEquals("one", again.md5());
        assertNotNull(again.buyerPaidAt());
        var business = new rupp.co.weather.features.billing.dto.CheckoutRequestDto("BUSINESS");
        assertEquals("two", billing.createKhqrCheckout(user, business).md5(), "another plan is another payment");
        assertEquals("three", billing.createKhqrCheckout(buyer(), PRO).md5(), "another buyer too");

        // Pressed by mistake: after a cancel the buyer can start again.
        var cancelled = billing.cancelPayment(user, "one");
        assertEquals("EXPIRED", cancelled.status());
        assertNull(cancelled.buyerPaidAt());
        assertEquals("four", billing.createKhqrCheckout(user, PRO).md5());
    }

    @Test void moneyThatIsLookedForStartsThePlanOnceByAPersonOrByBakong() throws Exception {
        long user = buyer();
        payment(user, "by-person", "PENDING", "-10 minutes", "1 day", "1 hour");
        payment(user, "by-bakong", "PENDING", "-10 minutes", "1 day", "1 hour");
        payment(user, "newer", "PENDING", "-1 minute", "1 day", "1 hour");
        bakongIsBlocked();
        var billing = billing();
        for (String md5 : List.of("by-person", "by-bakong")) assertNotNull(billing.verifyPayment(user, md5, true).buyerPaidAt());

        var boss = register(email(), "a-good-password");
        db.update("UPDATE users SET role='ROLE_ADMIN' WHERE id=?", boss.userId());
        var list = new ObjectMapper().readTree(asUser(boss.token(), "GET", "/api/v1/admin/payments").getContentAsString()).path("items");
        assertEquals(List.of(paymentId("by-bakong"), paymentId("by-person"), paymentId("newer")),
                List.of(list.path(0).path("id").asLong(), list.path(1).path("id").asLong(), list.path(2).path("id").asLong()), "payments to look at come first");
        assertTrue(list.path(0).path("buyerPaidAt").isString() && list.path(2).path("buyerPaidAt").isNull());

        assertEquals(204, asUser(boss.token(), "POST", "/api/v1/admin/payments/" + paymentId("by-person") + "/confirm").getStatus());
        var paid = billing.verifyPayment(user, "by-person", false);
        assertTrue(paid.subscriptionActivated(), "the buyer's open page sees it");
        assertNull(paid.buyerPaidAt());
        assertEquals(30, paidDays(user), 0.01);

        // The next day Bakong answers for the other one, without a person.
        thePauseIsOver();
        when(bakong.checkTransactionByMd5(any())).thenReturn(BANK_NOT_FOUND);
        when(bakong.checkTransactionByMd5("by-bakong")).thenReturn(BANK_PAID);
        bankKnowsLists();
        billing.checkUnfinishedPayments();
        assertEquals("PAID", paymentStatus("by-bakong"));
        assertEquals(60, paidDays(user), 0.01);
        verify(bakong, never()).checkTransactionByMd5("by-person");
        String after = asUser(boss.token(), "GET", "/api/v1/admin/payments").getContentAsString();
        assertFalse(after.contains("\"buyerPaidAt\":\""), after);
    }

    @Test void anAdministratorCanConfirmAPaymentOnceWithoutBakong() throws Exception {
        long user = buyer();
        payment(user, "seen", "PENDING", "-1 minute", "1 day", "-1 minute");
        payment(user, "cancelled", "EXPIRED", "-1 hour", "1 day", "-1 minute");
        db.update("UPDATE bakong_budget SET limit_reached=TRUE,blocked_until=now()+interval '1 hour'");
        String seen = "/api/v1/admin/payments/" + db.queryForObject("SELECT id FROM payment_transactions WHERE md5='seen'", Long.class) + "/confirm";
        String cancelled = "/api/v1/admin/payments/" + db.queryForObject("SELECT id FROM payment_transactions WHERE md5='cancelled'", Long.class) + "/confirm";
        var boss = register(email(), "a-good-password");
        assertEquals(403, asUser(null, "POST", seen).getStatus());
        assertEquals(403, asUser(boss.token(), "POST", seen).getStatus());
        assertEquals("PENDING", paymentStatus("seen"));

        db.update("UPDATE users SET role='ROLE_ADMIN',full_name='Boss Name' WHERE id=?", boss.userId());
        assertEquals(404, asUser(boss.token(), "POST", "/api/v1/admin/payments/0/confirm").getStatus());
        List<Integer> answers = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(4)) {
            List<Future<Integer>> runs = new ArrayList<>();
            for (int i = 0; i < 4; i++) runs.add(pool.submit(() -> asUser(boss.token(), "POST", seen).getStatus()));
            for (var run : runs) answers.add(run.get(20, TimeUnit.SECONDS));
        }
        assertEquals(List.of(204, 409, 409, 409), answers.stream().sorted().toList());
        assertEquals("PAID", paymentStatus("seen"));
        assertEquals(30, paidDays(user), 0.1);
        assertEquals(boss.userId(), db.queryForObject("SELECT confirmed_by FROM payment_transactions WHERE md5='seen'", Long.class));
        assertTrue(asUser(boss.token(), "GET", "/api/v1/admin/payments").getContentAsString().contains("\"confirmedBy\":\"Boss Name\""));

        // The buyer cancelled by mistake after paying.
        assertEquals(204, asUser(boss.token(), "POST", cancelled).getStatus());
        assertEquals(60, paidDays(user), 0.1);
        // Bakong's own answer later must not add another month.
        when(bakong.checkTransactionByMd5(any())).thenReturn(BANK_PAID);
        db.update("UPDATE bakong_budget SET blocked_until=NULL");
        billing().checkUnfinishedPayments();
        assertTrue(billing().verifyPayment(user, "seen", true).subscriptionActivated());
        verify(bakong, never()).checkTransactionByMd5(any());
        assertEquals(60, paidDays(user), 0.1);
    }

    @Test void aPressJustAfterACheckIsAnsweredSoon() {
        long user = buyer();
        payment(user, "impatient", "PENDING", "-4 minutes", "1 day", "3 minutes");
        db.update("UPDATE payment_transactions SET last_checked_at=now()-interval '2 seconds',check_count=5");
        when(bakong.checkTransactionByMd5("impatient")).thenReturn(BANK_PAID);
        assertEquals("PENDING", billing().verifyPayment(user, "impatient", true).status());
        verify(bakong, never()).checkTransactionByMd5(any());
        assertEquals(18, db.queryForObject("SELECT extract(epoch FROM next_check_at-now()) FROM payment_transactions", Double.class), 3);
        db.update("UPDATE payment_transactions SET next_check_at=now()-interval '1 second'");
        assertTrue(billing().verifyPayment(user, "impatient", false).subscriptionActivated());
    }

    @Test void withoutAListCheckPaymentsAreStillFoundOneByOne() {
        long user = buyer();
        payment(user, "a", "PENDING", "-5 minutes", "1 day", "-2 minutes");
        payment(user, "b", "PENDING", "-5 minutes", "1 day", "-1 minute");
        when(bakong.checkTransactionByMd5(any())).thenReturn(BANK_PAID);
        when(bakong.checkTransactionsByMd5(any())).thenThrow(org.springframework.web.client.HttpClientErrorException.create(
                org.springframework.http.HttpStatus.NOT_FOUND, "", new org.springframework.http.HttpHeaders(), new byte[0], null));
        var billing = billing();
        billing.checkUnfinishedPayments();
        assertEquals("PAID", paymentStatus("a"));
        billing.checkUnfinishedPayments();
        assertEquals("PAID", paymentStatus("b"));
        verify(bakong, times(1)).checkTransactionsByMd5(any());
    }

    @Test void renewingWithTenDaysLeftGivesFortyDays() {
        long user = buyer();
        db.update("INSERT INTO user_subscriptions(user_id,plan_code,status,starts_at,expires_at,created_at) "
                + "VALUES (?,'PRO_FARM','ACTIVE',now()-interval '20 days',now()+interval '10 days',now())", user);
        payment(user, "renewal", "PENDING", "-1 minute", "1 day", "1 minute");
        when(bakong.checkTransactionByMd5("renewal")).thenReturn(BANK_PAID);
        assertTrue(billing().verifyPayment(user, "renewal", true).subscriptionActivated());
        assertEquals(40, paidDays(user), 0.01);
        assertEquals("PRO_FARM", billing().getEffectivePlan(user).getCode());
    }

    @Test void competingInstancesAddEveryPaymentOnce() throws Exception {
        long user = buyer();
        payment(user, "first", "PENDING", "-1 minute", "1 day", "-1 minute");
        payment(user, "second", "PENDING", "-1 minute", "1 day", "-1 minute");
        when(bakong.checkTransactionByMd5(any())).thenReturn(BANK_PAID);
        bankKnowsLists();
        var service = billing();
        try (var pool = Executors.newFixedThreadPool(8)) {
            var start = new CountDownLatch(1);
            var runs = new ArrayList<Future<?>>();
            for (int i = 0; i < 8; i++) {
                int run = i;
                runs.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    if (run % 2 == 0) service.checkUnfinishedPayments();
                    else service.verifyPayment(user, run % 4 == 1 ? "first" : "second", run > 4);
                    return null;
                }));
            }
            start.countDown();
            for (var run : runs) run.get(20, TimeUnit.SECONDS);
        }
        assertEquals(2, db.queryForObject("SELECT count(*) FROM user_subscriptions WHERE user_id=?", Integer.class, user));
        assertEquals(60, paidDays(user), 0.01);
    }

    // ------------------------------------------------------------------ alert lifecycle and delivery

    private static final Duration COOLDOWN = Duration.ofHours(3);
    @MockitoBean TelegramBotClient telegram;
    @MockitoSpyBean AlertDeliveryPolicy policy;
    @Autowired AlertLifecycleService lifecycle;
    @Autowired NotificationService notifications;
    @Autowired AlertService service;
    @Autowired WeatherAlertRepository alertRows;
    @Autowired JdbcTemplate db;

    @AfterEach void removeAlertRows() {
        db.update("DELETE FROM alert_deliveries");
        db.update("DELETE FROM alert_incident_state");
        db.update("DELETE FROM notification_logs");
        db.update("DELETE FROM weather_alerts");
        db.update("DELETE FROM notification_subscriptions");
        db.update("DELETE FROM alert_rules WHERE user_id IS NOT NULL");
    }

    private long subscription(String code, long user) {
        return db.queryForObject("INSERT INTO notification_subscriptions(location_code,channel,target,user_id,created_at) "
                + "VALUES (?,'TELEGRAM','1',?,now()) RETURNING id", Long.class, code, user);
    }

    private static WeatherAlert alert(String severity) {
        var now = OffsetDateTime.now();
        return WeatherAlert.builder().locationCode("120404").metric("PRECIP_MM").severity(severity).alertType("PUBLIC_HAZARD")
                .locationNameEn("Tuek L'ak Ti Muoy, Phnom Penh").locationNameKh("ទឹកល្អក់ទី ១, រាជធានីភ្នំពេញ").provider("Open-Meteo")
                .evidenceKind("MODEL_ESTIMATE").evidenceScope("MODEL_GRID").validFrom(now.minusHours(1)).validTo(now)
                .messageEn("test").messageKh("test").happeningEn("test").happeningKh("test").impactEn("test").impactKh("test")
                .solutionEn("test").solutionKh("test").triggeredAt(now).expiresAt(now.plusHours(1)).active(true).build();
    }

    private int queued() {
        return db.queryForObject("SELECT count(*) FROM alert_deliveries", Integer.class);
    }

    // 26, 27, 28
    @Test void cooldownIgnoresChannelsAndOnlyAHigherSeverityBreaksIt() {
        long telegramSub = subscription("120404", 101);
        long otherSub = subscription("120404", 102);
        var t = OffsetDateTime.now();
        var first = alert("MODERATE");
        assertEquals(Outcome.NOTIFIED, lifecycle.raise(first, List.of(telegramSub), COOLDOWN, t));
        assertEquals(Outcome.REFRESHED, lifecycle.raise(alert("MODERATE"), List.of(telegramSub), COOLDOWN, t));
        assertEquals(Outcome.REFRESHED, lifecycle.raise(alert("MODERATE"), List.of(otherSub), COOLDOWN, t));
        assertEquals(1, queued());
        assertEquals(Outcome.NOTIFIED, lifecycle.raise(alert("HIGH"), List.of(telegramSub, otherSub), COOLDOWN, t));
        assertEquals(2, queued(), "the superseded delivery is cancelled");
        assertEquals("SUPERSEDED", alertRows.findById(first.getId()).orElseThrow().getLifecycle());
        assertEquals(Outcome.REFRESHED, lifecycle.raise(alert("MODERATE"), List.of(telegramSub), COOLDOWN, t));
        assertEquals(Outcome.REFRESHED, lifecycle.raise(alert("HIGH"), List.of(telegramSub), COOLDOWN, t));
        assertEquals(Outcome.OUT_OF_ORDER, lifecycle.raise(alert("EXTREME"), List.of(telegramSub), COOLDOWN, t.minusHours(1)));
        assertEquals(1, db.queryForObject("SELECT count(*) FROM weather_alerts WHERE active", Integer.class));
    }

    @Test void quietHoursDoNotUseUpTheCooldown() {
        long sub = subscription("120404", 101);
        var t = OffsetDateTime.now();
        assertEquals(Outcome.RECORDED, lifecycle.raise(alert("HIGH"), List.of(), COOLDOWN, t));
        assertEquals(Outcome.NOTIFIED, lifecycle.raise(alert("HIGH"), List.of(sub), COOLDOWN, t));
    }

    // 29
    @Test void competingInstancesCreateOneAlertAndOneDelivery() throws Exception {
        long sub = subscription("120404", 101);
        var t = OffsetDateTime.now();
        try (var pool = Executors.newFixedThreadPool(8)) {
            var start = new CountDownLatch(1);
            var runs = new ArrayList<Future<Outcome>>();
            for (int i = 0; i < 8; i++) {
                runs.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return lifecycle.raise(alert("HIGH"), List.of(sub), COOLDOWN, t);
                }));
            }
            start.countDown();
            int notified = 0;
            for (var run : runs) if (run.get(20, TimeUnit.SECONDS) == Outcome.NOTIFIED) notified++;
            assertEquals(1, notified);
        }
        assertEquals(1, queued());
        assertEquals(1, db.queryForObject("SELECT count(*) FROM weather_alerts", Integer.class));
        doReturn(Optional.empty()).when(policy).check(any(), any(), any());
        when(telegram.sendMessage(any(), any())).thenAnswer(i -> { Thread.sleep(150); return true; });
        try (var pool = Executors.newFixedThreadPool(4)) {
            for (int i = 0; i < 4; i++) pool.submit(notifications::drainDeliveries);
        }
        verify(telegram, times(1)).sendMessage(any(), any());
    }

    // 30, 31
    @Test void onlyFreshEvidenceResolvesAnAlert() {
        long sub = subscription("120404", 101);
        var t = OffsetDateTime.now();
        var a = alert("HIGH");
        var key = IncidentKey.of(a);
        lifecycle.raise(a, List.of(sub), COOLDOWN, t);
        lifecycle.markUnverified(key, AlertSuppressionReason.SOURCE_UNAVAILABLE);
        var row = alertRows.findById(a.getId()).orElseThrow();
        assertEquals("UNVERIFIED", row.getLifecycle());
        assertNull(row.getResolvedAt());
        assertEquals(0, queued());
        assertEquals(1, service.listActiveAlerts("120404", null).size(), "still shown, marked unconfirmed");
        assertFalse(lifecycle.clear(key, t.minusMinutes(1)));
        assertTrue(lifecycle.clear(key, t.plusMinutes(1)));
        row = alertRows.findById(a.getId()).orElseThrow();
        assertEquals("RESOLVED", row.getLifecycle());
        assertFalse(row.isActive());
        assertNotNull(row.getResolvedAt());
        assertTrue(service.listActiveAlerts("120404", null).isEmpty());
        assertEquals(Outcome.RECORDED.name(), lifecycle.raise(alert("HIGH"), List.of(sub), COOLDOWN, t.plusMinutes(2)).name(),
                "the same severity stays quiet during the cooldown");
    }

    // 32
    @Test void expiredAlertsLeaveTheQueueAndTheList() {
        long sub = subscription("120404", 101);
        var a = alert("HIGH");
        a.setExpiresAt(OffsetDateTime.now().minusMinutes(1));
        lifecycle.raise(a, List.of(sub), COOLDOWN, OffsetDateTime.now());
        assertTrue(service.listActiveAlerts("120404", null).isEmpty());
        notifications.drainDeliveries();
        verifyNoInteractions(telegram);
        assertEquals("WEATHER_ALERT_SUPPRESSED", db.queryForObject("SELECT event_type FROM notification_logs", String.class));
        assertEquals(1, lifecycle.expire());
        assertEquals("EXPIRED", alertRows.findById(a.getId()).orElseThrow().getLifecycle());
    }

    @Autowired rupp.co.weather.features.alerts.service.AlertExplainer explainer;
    @Autowired rupp.co.weather.features.alerts.safety.AlertSafetyProperties alertSettings;
    private static final String EXPLAINED = "{\"explanationEn\":\"Paths can be slippery. Walk slowly.\",\"explanationKh\":\"ផ្លូវអាចរអិល។ សូមដើរយឺតៗ។\"}";

    private static WeatherAlert explained(String severity) {
        WeatherAlert a = alert(severity);
        a.setExplain(true);
        return a;
    }

    private String explanationState() {
        return db.queryForObject("SELECT explanation_state FROM weather_alerts ORDER BY id DESC LIMIT 1", String.class);
    }

    private void waitForExplanation() throws Exception {
        for (int i = 0; i < 100 && List.of("PENDING", "ASKING").contains(explanationState()); i++) Thread.sleep(50);
    }

    @Test void oneAiExplanationIsSharedByEverybodyAndTheMessageWaitsForIt() throws Exception {
        doReturn(Optional.empty()).when(policy).check(any(), any(), any());
        when(telegram.sendMessage(any(), any())).thenReturn(true);
        var ai = new java.util.concurrent.CountDownLatch(1);
        when(gemini.generateAnswer(any(), any())).thenAnswer(call -> {
            ai.await();
            return EXPLAINED;
        });
        var subs = List.of(subscription("120404", 101), subscription("120404", 102), subscription("120404", 103));
        lifecycle.raise(explained("MODERATE"), subs, COOLDOWN, OffsetDateTime.now());
        explainer.explainPending();
        notifications.drainDeliveries();
        assertEquals(3, queued(), "the message waits while the AI writes");
        ai.countDown();
        waitForExplanation();
        assertEquals("READY", explanationState());
        notifications.drainDeliveries();
        assertEquals(0, queued());
        verify(telegram, times(3)).sendMessage(any(), org.mockito.ArgumentMatchers.contains("ផ្លូវអាចរអិល។ សូមដើរយឺតៗ។"));
        verify(gemini, times(1)).generateAnswer(any(), any());

        // A newer value keeps the text; another severity removes it.
        lifecycle.raise(explained("MODERATE"), subs, COOLDOWN, OffsetDateTime.now());
        assertEquals("Paths can be slippery. Walk slowly.", alertRows.findAll().getFirst().getExplanationEn());
        lifecycle.raise(explained("ADVISORY"), subs, COOLDOWN, OffsetDateTime.now());
        assertNull(alertRows.findAll().getFirst().getExplanationEn());
        assertEquals("NONE", explanationState());
    }

    @Test void theAlertIsSentWithoutAnExplanationWhenTheAiCannotHelp() throws Exception {
        doReturn(Optional.empty()).when(policy).check(any(), any(), any());
        when(telegram.sendMessage(any(), any())).thenReturn(true);
        long sub = subscription("120404", 101);
        when(gemini.generateAnswer(any(), any())).thenReturn("{\"explanationEn\":\"Rain of 90 mm.\",\"explanationKh\":\"ភ្លៀង ៩០ មម។\"}")
                .thenReturn("not json").thenThrow(new IllegalStateException("quota"));
        for (int i = 0; i < 3; i++) {
            lifecycle.raise(explained("HIGH"), List.of(sub), Duration.ZERO, OffsetDateTime.now());
            explainer.explainPending();
            waitForExplanation();
            assertEquals("NONE", explanationState());
            notifications.drainDeliveries();
            assertEquals(0, queued());
        }
        // The AI never answers: the message goes out once the wait is over.
        var never = new java.util.concurrent.CountDownLatch(1);
        org.mockito.Mockito.reset(gemini);
        when(gemini.generateAnswer(any(), any())).thenAnswer(call -> {
            never.await();
            return null;
        });
        lifecycle.raise(explained("HIGH"), List.of(sub), Duration.ZERO, OffsetDateTime.now());
        explainer.explainPending();
        notifications.drainDeliveries();
        assertEquals(1, queued());
        db.update("UPDATE weather_alerts SET explanation_due_at = now() - interval '1 second' WHERE explanation_state = 'ASKING'");
        notifications.drainDeliveries();
        assertEquals(0, queued());
        never.countDown();
        waitForExplanation();
        verify(telegram, times(4)).sendMessage(any(), any());
        verify(telegram, never()).sendMessage(any(), org.mockito.ArgumentMatchers.contains("💡"));
    }

    @Test void theDailyMaximumStopsAiRequestsButNotAlerts() throws Exception {
        doReturn(Optional.empty()).when(policy).check(any(), any(), any());
        when(telegram.sendMessage(any(), any())).thenReturn(true);
        when(gemini.generateAnswer(any(), any())).thenReturn(EXPLAINED);
        long sub = subscription("120404", 101);
        int before = alertSettings.getAiExplanationDailyMax();
        alertSettings.setAiExplanationDailyMax(1);
        try {
            for (String expected : List.of("READY", "NONE")) {
                lifecycle.raise(explained("HIGH"), List.of(sub), Duration.ZERO, OffsetDateTime.now());
                explainer.explainPending();
                waitForExplanation();
                assertEquals(expected, explanationState());
                notifications.drainDeliveries();
                assertEquals(0, queued());
            }
        } finally {
            alertSettings.setAiExplanationDailyMax(before);
        }
        verify(gemini, times(1)).generateAnswer(any(), any());
    }

    // 40
    @Test void deliveryLogSaysWhatReallyHappened() {
        long sub = subscription("120404", 101);
        doReturn(Optional.empty()).when(policy).check(any(), any(), any());
        when(telegram.sendMessage(any(), any())).thenReturn(true)
                .thenThrow(new ResourceAccessException("x", new java.net.SocketTimeoutException()))
                .thenThrow(new ResourceAccessException("x", new java.net.ConnectException())).thenReturn(false);
        var t = OffsetDateTime.now();
        for (String expected : List.of("SENT", "UNKNOWN", "", "SKIPPED")) {
            db.update("DELETE FROM notification_logs");
            db.update("DELETE FROM alert_deliveries");
            lifecycle.raise(alert("HIGH"), List.of(sub), Duration.ZERO, t);
            db.update("DELETE FROM notification_logs");
            notifications.drainDeliveries();
            var statuses = db.queryForList("SELECT status FROM notification_logs", String.class);
            assertEquals(expected.isEmpty() ? List.of() : List.of(expected), statuses);
            assertEquals(expected.isEmpty() ? 1 : 0, queued(), "only a connection failure is retried");
        }
        db.update("DELETE FROM notification_logs");
        lifecycle.raise(alert("HIGH"), List.of(sub), Duration.ZERO, t);
        db.update("DELETE FROM notification_logs");
        db.update("UPDATE alert_deliveries SET state='SENDING', due_at=now()-interval '1 minute'");
        notifications.drainDeliveries();
        assertEquals("UNKNOWN", db.queryForObject("SELECT status FROM notification_logs", String.class));
        assertEquals(1, notifications.getRecentLogs(101L, false).size());
        assertTrue(notifications.getRecentLogs(102L, false).isEmpty());
    }

    // 38
    @Test void personalAlertsAreVisibleToTheirOwnerOnly(@Autowired AlertRuleRepository rules) {
        for (long owner : new long[]{101, 102}) {
            var rule = rules.saveAndFlush(AlertRule.builder().locationCode("120404").metric("UV").threshold(8).severity("HIGH")
                    .active(true).createdAt(OffsetDateTime.now()).userId(owner).build());
            var a = alert("ADVISORY");
            a.setRuleId(rule.getId());
            a.setUserId(owner);
            a.setAlertType("PERSONAL_REMINDER");
            lifecycle.raise(a, List.of(), COOLDOWN, OffsetDateTime.now());
        }
        var advice = alert("ADVISORY");
        advice.setUserId(101L);
        advice.setCropCode("RICE_WET");
        advice.setAlertType("PERSONAL_ADVISORY");
        lifecycle.raise(advice, List.of(), COOLDOWN, OffsetDateTime.now());
        doReturn(true).when(policy).entitled(101L);
        assertEquals(2, service.listActiveAlerts("120404", 101L).size());
        doReturn(false).when(policy).entitled(101L);
        assertEquals(1, service.listActiveAlerts("120404", 101L).size(), "paid advice disappears with the plan");
        assertEquals(1, service.listActiveAlerts("120404", 102L).size());
        assertTrue(service.listActiveAlerts("120404", null).isEmpty());
        assertTrue(service.listActiveAlerts(null, 103L).isEmpty());
    }

    @Test void migrationWithdrawsUnverifiedLegacyAlertsAndKeepsTheAuditTrail(@Autowired DataSource source) {
        var before = Flyway.configure().dataSource(source).schemas("legacy").target("15").load();
        before.migrate();
        db.update("INSERT INTO legacy.weather_alerts(location_code,metric,observed_value,severity,message_en,message_kh,triggered_at,active) VALUES "
                + "('12','FLOOD',45000,'EXTREME','x','x',now(),true), ('12','TEMP_C',39,'HIGH','x','x',now(),true), ('12','FLOOD',2100,'EXTREME','x','x',now(),false)");
        db.update("INSERT INTO legacy.notification_subscriptions(location_code,channel,target,user_id,created_at) VALUES ('12','EMAIL','a@example.invalid',5,now())");
        db.update("INSERT INTO legacy.alert_deliveries(alert_id,subscription_id) SELECT a.id, s.id FROM legacy.weather_alerts a, legacy.notification_subscriptions s WHERE a.active");
        db.update("INSERT INTO legacy.notification_logs(subscription_id,channel,target,message,status,sent_at) SELECT id,'EMAIL','a@example.invalid',"
                + "'EMAIL weather alerts connected for location 12.','SENT',now() FROM legacy.notification_subscriptions");
        db.update("INSERT INTO legacy.alert_rules(location_code,metric,threshold,severity,created_at,user_id) VALUES ('12','TEMP_C',38,'HIGH',now(),5), ('12','TEMP_C',37,'HIGH',now(),NULL)");

        Flyway.configure().dataSource(source).schemas("legacy").load().migrate();

        assertEquals(3, db.queryForObject("SELECT count(*) FROM legacy.weather_alerts", Integer.class));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM legacy.weather_alerts WHERE active", Integer.class));
        assertEquals(2, db.queryForObject("SELECT count(*) FROM legacy.weather_alerts WHERE resolution_reason='LEGACY_UNVERIFIED_FLOOD'", Integer.class));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM legacy.alert_deliveries", Integer.class));
        assertEquals(2, db.queryForObject("SELECT count(*) FROM legacy.notification_logs WHERE event_type='WEATHER_ALERT_SUPPRESSED' AND user_id=5", Integer.class));
        assertEquals(1, db.queryForObject("SELECT count(*) FROM legacy.notification_logs WHERE event_type='SUBSCRIPTION_CONNECTED'", Integer.class));
        assertEquals(2, db.queryForObject("SELECT count(*) FROM legacy.alert_rules WHERE active", Integer.class), "only the four seeded rules are switched off");
        assertEquals(0, db.queryForObject("SELECT count(*) FROM legacy.flood_baselines", Integer.class));
    }

    // ------------------------------------------------------------------ accounts

    @MockitoBean AccountMailer mailer;
    @Autowired AuthService auth;
    @Autowired AccountService accounts;
    @Autowired WebApplicationContext web;

    private final AtomicReference<String> mailedCode = new AtomicReference<>();

    private void mailWorks() {
        mailedCode.set(null);
        when(mailer.isAvailable()).thenReturn(true);
        doAnswer(call -> { mailedCode.set(call.getArgument(1)); return null; })
                .when(mailer).sendCode(any(), any(), org.mockito.ArgumentMatchers.anyBoolean(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    private String waitForCode() throws Exception {
        for (int i = 0; i < 100 && mailedCode.get() == null; i++) Thread.sleep(50);
        assertNotNull(mailedCode.get(), "a code was mailed");
        return mailedCode.get();
    }

    private int meStatus(String token) throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(web)
                .addFilters(web.getBean("springSecurityFilterChain", jakarta.servlet.Filter.class)).build();
        return mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token)).andReturn().getResponse().getStatus();
    }

    private static String email() {
        return UUID.randomUUID() + "@example.test";
    }

    private rupp.co.weather.features.auth.dto.AuthResponseDto register(String email, String password) {
        return auth.register(new RegisterRequestDto(email, null, "Test", password, "en", null));
    }

    @Test void weakPasswordsAreRefusedForNewAccounts() {
        for (String weak : List.of("short", "1234567890", "aaaaaaaaaaaa", "ក".repeat(30))) {
            assertThrows(ApiException.class, () -> register(email(), weak), weak);
        }
    }

    @Test void resettingAPasswordRemovesTheAccessOfWhoeverMadeTheAccount() throws Exception {
        mailWorks();
        String email = email();
        var stranger = register(email, "stranger-password");
        db.update("UPDATE users SET telegram_chat_id='777001' WHERE id=?", stranger.userId());
        assertEquals(200, meStatus(stranger.token()));

        accounts.forgotPassword(email);
        String code = waitForCode();
        assertThrows(ApiException.class, () -> accounts.resetPassword(email, "00000000".equals(code) ? "1" : "00000000", "owner-password"));
        accounts.resetPassword(email, code, "owner-password");
        assertThrows(ApiException.class, () -> accounts.resetPassword(email, code, "second-password"), "a code works once");

        assertEquals(403, meStatus(stranger.token()), "old sessions are signed out");
        assertThrows(ApiException.class, () -> auth.login(new LoginRequestDto(email, "stranger-password")));
        var owner = auth.login(new LoginRequestDto(email, "owner-password"));
        assertTrue(owner.emailVerified());
        assertEquals(200, meStatus(owner.token()));
        assertNull(db.queryForObject("SELECT telegram_chat_id FROM users WHERE id=?", String.class, owner.userId()));
    }

    @Test void codesAreLimitedAndUnknownEmailsLookTheSame() throws Exception {
        mailWorks();
        String email = email();
        var me = register(email, "a-good-password");
        accounts.forgotPassword(email());
        accounts.sendEmailCode(me.userId());
        String code = waitForCode();
        assertThrows(ApiException.class, () -> accounts.sendEmailCode(me.userId()), "not twice in a minute");
        for (int i = 0; i < 5; i++) assertThrows(ApiException.class, () -> accounts.verifyEmail(me.userId(), "wrong"));
        assertThrows(ApiException.class, () -> accounts.verifyEmail(me.userId(), code), "five wrong tries close the code");
        assertFalse(auth.getProfile(me.userId()).emailVerified());
        verify(mailer, times(1)).sendCode(any(), any(), org.mockito.ArgumentMatchers.anyBoolean(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test void emailAlertsNeedAConfirmedAddress() throws Exception {
        mailWorks();
        String email = email();
        var me = register(email, "a-good-password");
        var wish = new SubscriptionRequestDto("12", "EMAIL", email, "en");
        assertTrue(assertThrows(ApiException.class, () -> notifications.subscribe(me.userId(), wish)).getMessage().contains("confirm"));
        accounts.sendEmailCode(me.userId());
        accounts.verifyEmail(me.userId(), waitForCode());
        assertTrue(auth.getProfile(me.userId()).emailVerified());
    }

    @Test void signingOutEverywhereAndRoleChangesWorkAtOnce() throws Exception {
        var me = register(email(), "a-good-password");
        assertEquals(200, meStatus(me.token()));
        accounts.signOutEverywhere(me.userId());
        assertEquals(403, meStatus(me.token()));
        var again = auth.login(new LoginRequestDto(me.email(), "a-good-password"));
        assertEquals(200, meStatus(again.token()));
    }

    @Test void aPersonCanTakeOrRemoveTheirDataAndPaymentsStay() throws Exception {
        String email = email();
        var me = register(email, "a-good-password");
        long id = me.userId();
        payment(id, "del-1", "PAID", "-1 day", "1 day", null);
        subscription("12", id);
        db.update("INSERT INTO favorite_locations(user_id,location_code,label,created_at) VALUES (?,'12','Farm',now())", id);
        db.update("INSERT INTO ai_conversations(user_id,client_key,location_code,question,answer,model_used,created_at) VALUES (?,?,'12','q','a','m',now())", id, "user:" + id);

        var copy = accounts.export(id);
        assertEquals(1, ((List<?>) copy.get("payments")).size());
        assertEquals(1, ((List<?>) copy.get("aiQuestions")).size());
        assertFalse(copy.toString().contains("password"));

        accounts.delete(id);
        assertEquals(403, meStatus(me.token()));
        assertThrows(ApiException.class, () -> auth.login(new LoginRequestDto(email, "a-good-password")));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM ai_conversations WHERE user_id=?", Integer.class, id));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM favorite_locations WHERE user_id=?", Integer.class, id));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM notification_subscriptions WHERE user_id=? AND (active OR target<>'deleted')", Integer.class, id));
        assertEquals("PAID", paymentStatus("del-1"));
        assertNull(db.queryForObject("SELECT email FROM users WHERE id=?", String.class, id));
        assertNotNull(register(email, "a-good-password").token(), "the address can be used again");
    }

    // ------------------------------------------------------------------ API keys

    @Autowired rupp.co.weather.features.apiaccess.ApiKeyService apiKeys;

    private org.springframework.mock.web.MockHttpServletResponse open(String path, String key) throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(web)
                .addFilters(web.getBean("springSecurityFilterChain", jakarta.servlet.Filter.class)).build();
        var request = get(path);
        if (key != null) request.header("X-Api-Key", key);
        return mvc.perform(request).andReturn().getResponse();
    }

    private void businessPlan(long user, String end) {
        db.update("INSERT INTO user_subscriptions(user_id,plan_code,status,starts_at,expires_at,created_at) "
                + "VALUES (?,'BUSINESS','ACTIVE',now()-interval '30 days',now()+?::interval,now())", user, end);
    }

    @Test void anApiKeyWorksOnlyWithThePlanAndOnlyForOpenData() throws Exception {
        long id = register(email(), "a-good-password").userId();
        assertFalse(apiKeys.overview(id).allowed());
        assertEquals(403, assertThrows(ApiException.class, () -> apiKeys.create(id, "Mine")).getStatus().value());

        businessPlan(id, "1 day");
        var made = apiKeys.create(id, " Farm system ");
        assertEquals("Farm system", made.name());
        assertFalse(apiKeys.overview(id).toString().contains(made.key()), "the full key is shown once");
        assertEquals(0, db.queryForObject("SELECT count(*) FROM api_keys WHERE key_hash=? OR key_prefix=?", Integer.class, made.key(), made.key()));

        assertEquals(401, open("/api/v1/open/provinces", null).getStatus());
        assertEquals(401, open("/api/v1/open/provinces", made.key() + "x").getStatus());
        var good = open("/api/v1/open/provinces", made.key());
        assertEquals(200, good.getStatus());
        assertEquals("1000", good.getHeader("X-Daily-Limit"));
        assertEquals("999", good.getHeader("X-Daily-Remaining"));
        assertEquals(1, apiKeys.overview(id).usedToday());
        assertNotNull(apiKeys.overview(id).keys().getFirst().lastUsedAt());
        for (String closed : List.of("/api/v1/auth/me", "/api/v1/auth/api-keys", "/api/v1/billing/subscription", "/api/v1/admin/users", "/api/v1/open/nothing/../../auth/me")) {
            assertNotEquals(200, open(closed, made.key()).getStatus(), closed);
        }

        db.update("UPDATE user_subscriptions SET expires_at=now()-interval '1 second' WHERE user_id=?", id);
        assertEquals(403, open("/api/v1/open/provinces", made.key()).getStatus(), "the plan has ended");
    }

    @Test void deletedKeysAndOtherPeoplesKeys() throws Exception {
        long id = register(email(), "a-good-password").userId();
        long other = register(email(), "a-good-password").userId();
        businessPlan(id, "1 day");
        var made = apiKeys.create(id, "Mine");
        assertThrows(ApiException.class, () -> apiKeys.revoke(other, made.id()));
        assertEquals(200, open("/api/v1/open/provinces", made.key()).getStatus());
        apiKeys.revoke(id, made.id());
        assertEquals(401, open("/api/v1/open/provinces", made.key()).getStatus());

        var second = apiKeys.create(id, "Second");
        assertFalse(accounts.export(id).toString().contains(second.key()));
        accounts.delete(id);
        assertEquals(401, open("/api/v1/open/provinces", second.key()).getStatus());
    }

    @Test void theDailyLimitCoversAllKeysAndHoldsUnderParallelUse() throws Exception {
        long id = register(email(), "a-good-password").userId();
        businessPlan(id, "1 day");
        var keys = List.of(apiKeys.create(id, "A").key(), apiKeys.create(id, "B").key());
        db.update("INSERT INTO api_usage(user_id,day,requests) VALUES (?,(now() AT TIME ZONE 'Asia/Phnom_Penh')::date,995)", id);
        var ok = new AtomicInteger();
        try (var pool = Executors.newFixedThreadPool(4)) {
            List<Future<?>> all = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                String key = keys.get(i % 2);
                all.add(pool.submit(() -> { if (open("/api/v1/open/provinces", key).getStatus() == 200) ok.incrementAndGet(); return null; }));
            }
            for (var one : all) one.get(30, TimeUnit.SECONDS);
        }
        assertEquals(5, ok.get());
        assertEquals(1000, apiKeys.overview(id).usedToday());

        try (var pool = Executors.newFixedThreadPool(4)) {
            List<Future<Boolean>> all = new ArrayList<>();
            for (int i = 0; i < 8; i++) all.add(pool.submit(() -> {
                try { apiKeys.create(id, "More"); return true; } catch (ApiException full) { return false; }
            }));
            for (var one : all) one.get(30, TimeUnit.SECONDS);
        }
        assertEquals(5, apiKeys.overview(id).keys().size());
    }

    @Test void oneAccountCannotSendTooManyRequestsInAMinute() throws Exception {
        long id = register(email(), "a-good-password").userId();
        businessPlan(id, "1 day");
        String key = apiKeys.create(id, "Fast").key();
        for (int i = 0; i < 60; i++) assertEquals(200, open("/api/v1/open/provinces", key).getStatus());
        assertEquals(429, open("/api/v1/open/provinces", key).getStatus());
        assertEquals(60, apiKeys.overview(id).usedToday(), "a refused request is not counted");
    }

    private org.springframework.mock.web.MockHttpServletResponse asUser(String token, String method, String path) throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(web)
                .addFilters(web.getBean("springSecurityFilterChain", jakarta.servlet.Filter.class)).build();
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .request(org.springframework.http.HttpMethod.valueOf(method), java.net.URI.create(path));
        if (token != null) request.header("Authorization", "Bearer " + token);
        return mvc.perform(request).andReturn().getResponse();
    }

    @Test void onlyAnAdministratorSeesAccountsAndCanCancelAnyKey() throws Exception {
        String email = email();
        var person = register(email, "a-good-password");
        long id = person.userId();
        db.update("UPDATE users SET telegram_chat_id=?, full_name='Sok 100% Dara' WHERE id=?", "tg" + id, id);
        businessPlan(id, "1 day");
        payment(id, "admin-" + id, "PAID", "-1 day", "1 day", null);
        var made = apiKeys.create(id, "Leaked");
        assertEquals(200, open("/api/v1/open/provinces", made.key()).getStatus());
        var boss = register(email(), "a-good-password");

        for (String path : List.of("users", "payments", "api-customers")) {
            assertEquals(403, asUser(null, "GET", "/api/v1/admin/" + path).getStatus());
            assertEquals(403, asUser(boss.token(), "GET", "/api/v1/admin/" + path).getStatus(), path);
        }
        assertEquals(403, asUser(boss.token(), "DELETE", "/api/v1/admin/api-keys/" + made.id()).getStatus());
        assertEquals(200, open("/api/v1/open/provinces", made.key()).getStatus());

        db.update("UPDATE users SET role='ROLE_ADMIN' WHERE id=?", boss.userId());
        String users = asUser(boss.token(), "GET", "/api/v1/admin/users?q=" + email).getContentAsString();
        assertTrue(users.contains("\"total\":1") && users.contains("BUSINESS") && users.contains("\"telegramLinked\":true"), users);
        String payments = asUser(boss.token(), "GET", "/api/v1/admin/payments?status=paid").getContentAsString();
        assertTrue(payments.contains(email), payments);
        String customers = asUser(boss.token(), "GET", "/api/v1/admin/api-customers").getContentAsString();
        assertTrue(customers.contains(email) && customers.contains("Leaked"), customers);
        for (String answer : List.of(users, payments, customers)) {
            for (String secret : List.of(made.key(), "tg" + id, "$2a$", "hash", "admin-" + id)) assertFalse(answer.contains(secret), secret);
        }

        assertEquals(204, asUser(boss.token(), "DELETE", "/api/v1/admin/api-keys/" + made.id()).getStatus());
        assertEquals(404, asUser(boss.token(), "DELETE", "/api/v1/admin/api-keys/" + made.id()).getStatus());
        assertEquals(401, open("/api/v1/open/provinces", made.key()).getStatus());
        assertFalse(asUser(boss.token(), "GET", "/api/v1/admin/api-customers").getContentAsString().contains(email));
    }

    @Test void adminSearchTreatsSpecialCharactersAsTextAndPages(@Autowired rupp.co.weather.features.admin.service.AdminAccountsService admin) {
        String mark = "Mark" + UUID.randomUUID().toString().substring(0, 8);
        for (int i = 0; i < 21; i++) {
            long id = register(email(), "a-good-password").userId();
            db.update("UPDATE users SET full_name=? WHERE id=?", mark + (i == 0 ? "_a%b" : "xaxb"), id);
        }
        assertEquals(21, admin.users(mark.toLowerCase(), 0).total());
        assertEquals(20, admin.users(mark, 0).items().size());
        assertEquals(1, admin.users(mark, 1).items().size());
        assertEquals(1, admin.users(mark + "_a%b", 0).total());
        assertEquals(0, admin.users(mark, Integer.MAX_VALUE).items().size());
        assertEquals(20, admin.users(mark, -5).items().size());
        assertThrows(ApiException.class, () -> admin.payments("OTHER", 0));
    }

    @Test void buyingBusinessForTenDollarsOpensTheApi() throws Exception {
        var billing = billing();
        var plan = billing.listPlans().stream().filter(p -> "BUSINESS".equals(p.getCode())).findFirst().orElseThrow();
        assertEquals(10.0, plan.getPriceUsd());
        long id = buyer();
        // Farmer Pro was paid for a longer time than Business will be.
        db.update("INSERT INTO user_subscriptions(user_id,plan_code,status,starts_at,expires_at,created_at) "
                + "VALUES (?,'PRO_FARM','ACTIVE',now(),now()+interval '90 days',now())", id);
        String code = "business-" + id;
        when(bakong.generateKhqr(eq(10.0), eq("USD"), anyString(), any(), any())).thenReturn("qr-" + code);
        when(bakong.md5Hex("qr-" + code)).thenReturn(code);
        assertEquals(10.0, billing.createKhqrCheckout(id, new rupp.co.weather.features.billing.dto.CheckoutRequestDto("BUSINESS")).amount());
        assertEquals(403, assertThrows(ApiException.class, () -> apiKeys.create(id, "Too early")).getStatus().value());

        // The bank reports the Farmer Pro price: not enough for Business.
        when(bakong.checkTransactionByMd5(code)).thenReturn(BANK_PAID);
        assertFalse(billing.verifyPayment(id, code, true).subscriptionActivated());
        assertEquals("PRO_FARM", billing.getEffectivePlan(id).getCode());

        when(bakong.checkTransactionByMd5(code)).thenReturn(bakongAnswer(
                "{\"responseCode\":0,\"data\":{\"toAccountId\":\"shop@test\",\"currency\":\"USD\",\"amount\":10}}"));
        db.update("UPDATE payment_transactions SET last_checked_at=now()-interval '1 hour'");
        assertTrue(billing.verifyPayment(id, code, true).subscriptionActivated());
        assertEquals("BUSINESS", billing.getEffectivePlan(id).getCode(), "the better plan counts, not the one that ends last");
        assertEquals("BUSINESS", billing.getActiveSubscription(id).getPlanCode());
        var made = apiKeys.create(id, "Paid");
        assertEquals("1000", open("/api/v1/open/provinces", made.key()).getHeader("X-Daily-Limit"));

        db.update("UPDATE user_subscriptions SET expires_at=now()-interval '1 second' WHERE user_id=? AND plan_code='BUSINESS'", id);
        assertEquals("PRO_FARM", billing.getEffectivePlan(id).getCode(), "the older plan goes on");
        assertEquals(403, open("/api/v1/open/provinces", made.key()).getStatus());
    }

    // ------------------------------------------------------------------ Telegram login

    private static JsonNode opened(String token, long person) {
        return bakongAnswer("{\"message\":{\"text\":\"/start login_%s\",\"chat\":{\"id\":%d,\"type\":\"private\"},\"from\":{\"id\":%d,\"first_name\":\"Dara\"}}}"
                .formatted(token, person, person));
    }

    private static JsonNode pressed(String data, long person) {
        return bakongAnswer("{\"callback_query\":{\"data\":\"%s\",\"from\":{\"id\":%d,\"first_name\":\"Dara\"},\"message\":{\"chat\":{\"id\":%d,\"type\":\"private\"}}}}"
                .formatted(data, person, person));
    }

    @Test void openingATelegramLinkIsNotEnoughToSignIn(@Autowired TelegramBotLoginService login, @Autowired TelegramProperties settings) throws Exception {
        String before = settings.getBotToken();
        settings.setEnabled(true);
        settings.setBotToken("test-only");
        try {
            String secret = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest("webhook:test-only".getBytes(java.nio.charset.StandardCharsets.UTF_8))).substring(0, 32);
            var started = login.startLogin(null, "en");
            String token = (String) started.get("token");
            login.handleWebhookUpdate(secret, opened(token, 900001));
            assertEquals("PENDING", login.checkStatus(token).get("status"));
            verify(telegram).askYesNo(org.mockito.ArgumentMatchers.eq("900001"),
                    org.mockito.ArgumentMatchers.contains((String) started.get("matchCode")), any(), any(), any(), any());

            login.handleWebhookUpdate(secret, pressed("yes:" + token, 900002));
            assertEquals("PENDING", login.checkStatus(token).get("status"), "another person cannot approve it");
            login.handleWebhookUpdate(secret, pressed("yes:" + token, 900001));
            var result = login.checkStatus(token);
            assertEquals("APPROVED", result.get("status"));
            assertEquals(200, meStatus((String) result.get("token")));

            String second = (String) login.startLogin(null, "en").get("token");
            login.handleWebhookUpdate(secret, opened(second, 900001));
            login.handleWebhookUpdate(secret, pressed("no:" + second, 900001));
            login.handleWebhookUpdate(secret, pressed("yes:" + second, 900001));
            assertEquals("FAILED", login.checkStatus(second).get("status"));
        } finally {
            settings.setEnabled(false);
            settings.setBotToken(before);
        }
    }

    // ------------------------------------------------------------------ several server copies, and the AI fallback

    @Test void aSharedJobRunsOnceAndTheOtherCopyIsTold() throws Exception {
        var first = new SharedJobs(db);
        var second = new SharedJobs(db);
        var runs = new AtomicInteger();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            List<Future<Boolean>> results = new ArrayList<>();
            for (var copy : List.of(first, second)) results.add(pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return copy.run("test-job", Duration.ofMinutes(5), runs::incrementAndGet);
            }));
            start.countDown();
            boolean firstRan = results.get(0).get(20, TimeUnit.SECONDS);
            assertNotEquals(firstRan, results.get(1).get(20, TimeUnit.SECONDS));
            assertEquals(1, runs.get());
            assertFalse((firstRan ? first : second).finishedElsewhere("test-job"));
            assertTrue((firstRan ? second : first).finishedElsewhere("test-job"));
            assertFalse((firstRan ? second : first).finishedElsewhere("test-job"), "told once");
            db.update("UPDATE job_leases SET until_at = now() - interval '1 second' WHERE job_name='test-job'");
            assertTrue(first.run("test-job", Duration.ofMinutes(5), runs::incrementAndGet), "a stopped copy does not block the job for ever");
        } finally {
            db.update("DELETE FROM job_leases WHERE job_name='test-job'");
        }
    }

    private org.springframework.mock.web.MockHttpServletResponse askApi(String key, String json) throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(web)
                .addFilters(web.getBean("springSecurityFilterChain", jakarta.servlet.Filter.class)).build();
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/open/ai/ask")
                .contentType("application/json").content(json);
        if (key != null) request.header("X-Api-Key", key);
        return mvc.perform(request).andReturn().getResponse();
    }

    @MockitoBean rupp.co.weather.features.ai.client.GeminiClient gemini;

    @Test void aiThroughTheApiHasItsOwnLimitAndStaysOutOfTheChats(@Autowired AiAdvisorService advisor) throws Exception {
        long id = register(email(), "a-good-password").userId();
        businessPlan(id, "1 day");
        String key = apiKeys.create(id, "AI").key();
        String question = "{\"question\":\"How do I use this?\"}";
        assertEquals(401, askApi(null, question).getStatus());
        assertEquals(400, askApi(key, "{\"question\":\" \"}").getStatus());
        assertEquals(400, askApi(key, "{\"question\":\"" + "x".repeat(1001) + "\"}").getStatus());
        assertEquals(503, askApi(key, question).getStatus(), "no stand-in answer when the AI is down");
        assertEquals(0, apiKeys.overview(id).aiUsedToday());

        when(gemini.isConfigured()).thenReturn(true);
        when(gemini.streamAnswer(anyString(), anyString(), any(), any(), any(), any())).thenReturn("A test answer");
        var good = askApi(key, question);
        assertEquals(200, good.getStatus());
        assertTrue(good.getContentAsString().contains("A test answer"));
        assertEquals(1, apiKeys.overview(id).aiUsedToday());
        assertTrue(advisor.getRecentHistory(id).isEmpty(), "not mixed with the owner's own chats");
        assertTrue(accounts.export(id).toString().contains("How do I use this?"), "but part of the owner's data");

        db.update("INSERT INTO ai_conversations(user_id,client_key,location_code,question,answer,model_used,created_at) "
                + "SELECT ?,?,'KH','q','a','test',now() FROM generate_series(1,99)", id, "api:" + id);
        assertEquals(429, askApi(key, question).getStatus());
        assertEquals("A test answer", advisor.ask(null, null, "On the website", null, null, id, "192.0.2.78").answer(), "the website limit is separate");
        assertEquals(1, advisor.getRecentHistory(id).size());

        db.update("UPDATE user_subscriptions SET expires_at=now()-interval '1 second' WHERE user_id=?", id);
        assertEquals(403, askApi(key, question).getStatus());
    }

    @Test void apiWarningsAreNeverMistakenForAnOfficialAllClear() throws Exception {
        long id = register(email(), "a-good-password").userId();
        long other = register(email(), "a-good-password").userId();
        businessPlan(id, "1 day");
        String key = apiKeys.create(id, "Warnings").key();
        db.update("INSERT INTO provinces(code,name_en,name_kh,weather_api_province) VALUES ('97','Test place','Test place','Test') ON CONFLICT DO NOTHING");
        for (Object[] one : new Object[][]{{null, "PUBLIC-ONE"}, {other, "PRIVATE-ONE"}}) {
            db.update("INSERT INTO weather_alerts(alert_type,location_code,metric,severity,message_en,message_kh,triggered_at,active,lifecycle,expires_at,user_id) "
                    + "VALUES ('PUBLIC_HAZARD','97','TEMP_C','HIGH',?,'km',now(),true,'ACTIVE',now()+interval '1 hour',?)", one[1], one[0]);
        }
        try {
            String found = open("/api/v1/open/alerts?code=97", key).getContentAsString();
            assertTrue(found.contains("PUBLIC-ONE") && found.contains("\"official\":false") && found.contains("not mean that the place is safe"), found);
            assertFalse(found.contains("PRIVATE-ONE"), "other people's reminders stay private");
            assertEquals(404, open("/api/v1/open/alerts?code=98", key).getStatus());
            assertEquals(400, open("/api/v1/open/alerts", key).getStatus());
            String flood = open("/api/v1/open/flood-risk?code=97", key).getContentAsString();
            assertTrue(flood.contains("UNKNOWN") && flood.contains("\"official\":false") && flood.contains("does not mean the area is safe"), flood);
            assertEquals(200, open("/api/v1/open/farming/crops", key).getStatus());
            assertEquals(404, open("/api/v1/open/farming/advice?code=97&crop=NOTHING", key).getStatus());
        } finally {
            db.update("DELETE FROM weather_alerts WHERE location_code='97'");
            db.update("DELETE FROM provinces WHERE code='97'");
        }
    }

    @Test void everybodyReadsCropNumbersAndOnlyAnAdministratorChangesThem() throws Exception {
        String numbers = asUser(null, "GET", "/api/v1/agriculture/numbers").getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(numbers.contains("\"code\":\"MANGO\"") && numbers.contains("6560") && numbers.contains("ស្វាយ") && numbers.contains("\"date\":\"2024-06-30\""), numbers);
        assertEquals(200, asUser(null, "GET", "/api/v1/agriculture/soil?code=020401").getStatus());
        assertEquals(400, asUser(null, "GET", "/api/v1/agriculture/soil?code=abc").getStatus());

        var person = register(email(), "a-good-password");
        for (String token : java.util.Arrays.asList(null, person.token())) {
            assertEquals(403, asUser(token, "GET", "/api/v1/admin/crop-numbers").getStatus());
            assertEquals(403, asUser(token, "POST", "/api/v1/admin/crop-numbers/1/reject").getStatus());
            assertEquals(403, asUser(token, "POST", "/api/v1/admin/crop-numbers/check?source=WFP").getStatus());
        }
        db.update("UPDATE users SET role='ROLE_ADMIN' WHERE id=?", person.userId());
        String view = asUser(person.token(), "GET", "/api/v1/admin/crop-numbers").getContentAsString();
        assertTrue(view.contains("\"waiting\":[]") && view.contains("\"kinds\":[\"USD_RATE\"]"), view);
        assertEquals(400, asUser(person.token(), "POST", "/api/v1/admin/crop-numbers/check?source=OTHER").getStatus());
        assertEquals(409, asUser(person.token(), "POST", "/api/v1/admin/crop-numbers/999999/accept").getStatus());
    }

    @MockitoBean rupp.co.weather.features.ai.service.MinioStorageService files;

    @Test void aScanWaitsForAnAdministratorAndIsNotOpenedAgain(@Autowired rupp.co.weather.features.ai.service.KnowledgeIngestionService library) throws Exception {
        byte[] scan;
        try (var document = new org.apache.pdfbox.pdmodel.PDDocument(); var out = new java.io.ByteArrayOutputStream()) {
            document.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            document.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            document.save(out);
            scan = out.toByteArray();
        }
        when(files.isEnabled()).thenReturn(true);
        when(files.getBucket()).thenReturn("test-bucket");
        when(files.listPdfObjects()).thenReturn(List.of(new rupp.co.weather.features.ai.service.MinioStorageService.MinioPdfObject("agriculture/odc_\u179f\u17d2\u179a\u17bc\u179c.pdf", "etag1", scan.length)));
        when(files.downloadObject(any(), any())).thenReturn(scan);
        for (int i = 0; i < 3; i++) library.syncFromMinio();
        verify(files, times(1)).downloadObject(any(), any());
        assertEquals("NEEDS_AI 2", db.queryForObject("SELECT status || ' ' || page_count FROM knowledge_documents WHERE storage_bucket='test-bucket'", String.class));

        long id = db.queryForObject("SELECT id FROM knowledge_documents WHERE storage_bucket='test-bucket'", Long.class);
        var person = register(email(), "a-good-password");
        assertEquals(403, asUser(person.token(), "POST", "/api/v1/ai/documents/" + id + "/read").getStatus());
        assertEquals(403, asUser(null, "GET", "/api/v1/ai/documents/reader").getStatus());
        db.update("UPDATE users SET role='ROLE_ADMIN' WHERE id=?", person.userId());
        when(gemini.isConfigured()).thenReturn(true);
        assertTrue(asUser(person.token(), "GET", "/api/v1/ai/documents/reader").getContentAsString().contains("\"dailyPages\":100"));
        assertEquals(202, asUser(person.token(), "POST", "/api/v1/ai/documents/" + id + "/read").getStatus());
        assertEquals(409, asUser(person.token(), "POST", "/api/v1/ai/documents/" + id + "/read").getStatus());
        assertTrue(asUser(person.token(), "GET", "/api/v1/ai/documents").getContentAsString().contains("AI_QUEUED"));
        assertEquals(204, asUser(person.token(), "DELETE", "/api/v1/ai/documents/" + id + "/read").getStatus());
        db.update("DELETE FROM knowledge_documents WHERE id=?", id);
    }

    @Test void theAiGetsTheAskedPlaceItsForecastAndTheLanguage(@Autowired AiAdvisorService advisor) {
        when(gemini.isConfigured()).thenReturn(true);
        when(gemini.streamAnswer(anyString(), anyString(), any(), any(), any(), any())).thenReturn("A test answer");
        db.update("INSERT INTO provinces(code,name_kh,name_en,weather_api_province,lat,lng) VALUES ('02','បាត់ដំបង','Battambang','Battambang',13.09,103.19),"
                + "('12','ភ្នំពេញ','Phnom Penh','Phnom Penh',11.55,104.92) ON CONFLICT DO NOTHING");
        db.update("INSERT INTO forecast_snapshots(location_code,lat,lng,payload_json,fetched_at) VALUES ('02',13.09,103.19,?,now()) "
                + "ON CONFLICT (location_code) DO UPDATE SET payload_json=EXCLUDED.payload_json, fetched_at=now()",
                rupp.co.weather.features.alerts.safety.Fixtures.dryDay().toString());
        var prompt = org.mockito.ArgumentCaptor.forClass(String.class);

        var answer = advisor.ask("12", null, "Which days may have rain in Battambang?", "User: សួស្តី", null, null, "192.0.2.90");
        assertEquals("02", answer.locationCode(), "the place in the question comes before the one selected on the page");
        advisor.ask("12", null, "តើថ្ងៃនេះអាកាសធាតុយ៉ាងណា?", null, null, null, "192.0.2.90");
        verify(gemini, times(2)).streamAnswer(anyString(), prompt.capture(), any(), any(), any(), any());
        String first = prompt.getAllValues().getFirst();
        assertTrue(first.contains("\"dailyForecast\":[{\"date\"") && first.contains("\"rainMm\":0.0") && first.contains("\"nextHours\":[{\"time\""));
        assertFalse(first.contains("Phnom Penh"));
        assertTrue(first.strip().endsWith("even if the data above is in Khmer.") && first.contains("ANSWER LANGUAGE: English"));
        String second = prompt.getAllValues().getLast();
        assertTrue(second.contains("ANSWER LANGUAGE: Khmer") && second.contains("Phnom Penh"));
        // Only the Khmer question needs English words for the PDF search.
        verify(gemini, times(1)).generateAnswer(anyString(), eq("តើថ្ងៃនេះអាកាសធាតុយ៉ាងណា?"));
        verify(gemini, times(1)).generateAnswer(anyString(), anyString());
        var rules = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(gemini, times(2)).streamAnswer(rules.capture(), anyString(), any(), any(), any(), any());
        assertTrue(rules.getValue().contains("- Mango: 6560 [Cambodia Agriculture Survey 2024") && rules.getValue().contains("NOT today's price"), "the numbers come from the database");
    }

    @Test void theAiAsksWhichVillageIsMeantAndUnderstandsTheReplies(@Autowired AiAdvisorService advisor, @Autowired org.springframework.context.ApplicationContext context) {
        when(gemini.isConfigured()).thenReturn(true);
        when(gemini.streamAnswer(anyString(), anyString(), any(), any(), any(), any())).thenReturn("A test answer");
        db.update("INSERT INTO provinces(code,name_kh,name_en,weather_api_province,lat,lng) VALUES ('02','បាត់ដំបង','Battambang','Battambang',13.09,103.19),"
                + "('12','ភ្នំពេញ','Phnom Penh','Phnom Penh',11.55,104.92) ON CONFLICT DO NOTHING");
        db.update("INSERT INTO districts(code,province_code,name_kh,name_en,lat,lng) VALUES ('0202','02','ថ្មគោល','Thma Koul',13.2,103.0),"
                + "('1201','12','ចំការមន','Chamkar Mon',11.5,104.9) ON CONFLICT DO NOTHING");
        db.update("INSERT INTO communes(code,province_code,district_code,name_kh,name_en,lat,lng) VALUES ('020203','02','0202','អូរតាគី','Ou Ta Ki',13.2,103.0),"
                + "('020204','02','0202','ជ្រៃ','Chrey',13.2,103.0),('120101','12','1201','ទន្លេបាសាក់','Tonle Basak',11.5,104.9) ON CONFLICT DO NOTHING");
        db.update("INSERT INTO villages(code,province_code,district_code,commune_code,name_kh,name_en,lat,lng) VALUES "
                + "('02020399','02','0202','020203','សាកល្បងមួយ','S''akalbang One',13.2,103.0),('02020499','02','0202','020204','សាកល្បងមួយ','S''akalbang One',13.2,103.0),"
                + "('12010199','12','1201','120101','សាកល្បងមួយ','S''akalbang One',11.5,104.9),('12010198','12','1201','120101','មួយ','One',11.5,104.9)");
        Object directory = context.getBean("placeDirectory");
        org.springframework.test.util.ReflectionTestUtils.setField(directory, "loaded", null);
        try {
            String question = "Will it rain in S'akalbang One village?";
            var prompt = org.mockito.ArgumentCaptor.forClass(String.class);
            assertEquals("120101", advisor.ask("120101", null, "Will it rain in Sakalbong One village?", null, null, null, "192.0.2.92").locationCode(),
                    "a wrong spelling keeps the selected place and is not read as the village One");
            assertEquals("12010199", advisor.ask("120101", null, question, null, null, null, "192.0.2.92").locationCode(), "the selected commune has one");
            assertEquals("02020399", advisor.ask(null, null, "ភូមិសាកល្បងមួយ ឃុំអូរតាគី មានភ្លៀងទេ?", null, null, null, "192.0.2.92").locationCode());

            assertNull(advisor.ask(null, null, question, null, null, null, "192.0.2.93").locationCode());
            assertNotNull(advisor.ask(null, null, "Battambang", "User: " + question + "\nAssistant: Which one?", null, null, "192.0.2.93"));
            assertEquals("02020399", advisor.ask(null, null, "Ou Ta Ki", "User: " + question + "\nAssistant: Which one?\nUser: Battambang\nAssistant: Which commune?",
                    null, null, "192.0.2.93").locationCode());

            verify(gemini, times(6)).streamAnswer(anyString(), prompt.capture(), any(), any(), any(), any());
            String first = prompt.getAllValues().get(3);
            assertTrue(first.contains("\"placeNotClear\":[{\"nameEn\":\"S'akalbang One\",\"nameKh\":\"សាកល្បងមួយ\",\"howMany\":3,\"choices\":[{\"level\":\"village\""), first);
            assertTrue(first.contains("\"communeEn\":\"Ou Ta Ki\"") && first.contains("\"districtEn\":\"Thma Koul\"") && first.contains("\"provinceEn\":\"Phnom Penh\""));
            assertTrue(prompt.getAllValues().get(4).contains("\"howMany\":2"), "only the two in Battambang are left");
        } finally {
            db.update("DELETE FROM villages WHERE name_kh IN ('សាកល្បងមួយ','មួយ')");
            org.springframework.test.util.ReflectionTestUtils.setField(directory, "loaded", null);
        }
    }

    @Test void anUnansweredQuestionIsNotSavedOrCounted(@Autowired AiAdvisorService advisor) {
        var answer = advisor.ask(null, null, "How do I use this website?", "User: hello", null, null, "192.0.2.77");
        assertEquals("rule-based-fallback", answer.modelUsed());
        assertEquals(0, db.queryForObject("SELECT count(*) FROM ai_conversations WHERE client_key='ip:192.0.2.77'", Integer.class));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM ai_usage_reservations WHERE client_key='ip:192.0.2.77'", Integer.class));
    }
}
