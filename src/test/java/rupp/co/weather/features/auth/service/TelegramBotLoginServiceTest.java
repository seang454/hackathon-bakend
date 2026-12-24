package rupp.co.weather.features.auth.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.notification.client.TelegramBotClient;
import rupp.co.weather.features.notification.config.TelegramProperties;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TelegramBotLoginServiceTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final TelegramBotLoginService service = new TelegramBotLoginService(jdbc,
            new TelegramProperties(), mock(TelegramBotClient.class), mock(AuthService.class),
            mock(TransactionTemplate.class));

    @Test void missingConfigurationRejectsWebhookBeforeDatabaseAccess() {
        assertThrows(ApiException.class, () -> service.handleWebhookUpdate(null, null));
        verifyNoInteractions(jdbc);
    }

    @Test void losingClaimDoesNotReturnPreviouslyReadToken() {
        String token = "a".repeat(32);
        when(jdbc.queryForList(anyString(), eq(token))).thenReturn(java.util.List.of(Map.of(
                "status", "APPROVED", "jwt_token", "test-only",
                "expires_at", Timestamp.from(Instant.now().plusSeconds(60)))));
        when(jdbc.update(contains("CONSUMED"), eq(token))).thenReturn(0, 1);
        assertEquals(Map.of("status", "EXPIRED"), service.checkStatus(token));
        assertEquals("test-only", service.checkStatus(token).get("token"));
    }
}
