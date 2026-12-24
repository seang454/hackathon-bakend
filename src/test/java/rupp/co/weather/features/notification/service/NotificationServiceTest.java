package rupp.co.weather.features.notification.service;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.alerts.service.AlertContentAnalyzer;
import rupp.co.weather.features.auth.domain.User;
import rupp.co.weather.features.auth.repository.UserRepository;
import rupp.co.weather.features.notification.dto.SubscriptionRequestDto;
import rupp.co.weather.features.notification.repository.NotificationLogRepository;
import rupp.co.weather.features.notification.repository.NotificationSubscriptionRepository;
import tools.jackson.databind.ObjectMapper;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NotificationServiceTest {
    @Test void retryIsBounded() {
        assertTrue(NotificationService.retry("FAILED", 1));
        assertTrue(NotificationService.retry("SKIPPED", 3));
        assertFalse(NotificationService.retry("FAILED", 4));
        assertFalse(NotificationService.retry("SENT", 1));
    }

    @Test void quietHoursMatchNightWindowInCambodia() {
        ZoneId ict = ZoneId.of("Asia/Phnom_Penh");
        assertTrue(NotificationService.isQuietHours(ZonedDateTime.of(2026, 6, 1, 22, 0, 0, 0, ict)));
        assertTrue(NotificationService.isQuietHours(ZonedDateTime.of(2026, 6, 1, 3, 30, 0, 0, ict)));
        assertFalse(NotificationService.isQuietHours(ZonedDateTime.of(2026, 6, 1, 6, 0, 0, 0, ict)));
        assertFalse(NotificationService.isQuietHours(ZonedDateTime.of(2026, 6, 1, 14, 15, 0, 0, ict)));
    }

    @Test void telegramAndHtmlEmailIncludeThreePartStructureAndAiTag() {
        String tg = NotificationService.formatTelegramMessage(
                "Battambang", "Heavy rain 38.5 mm", "Slippery roads & crop wash-off", "Pause spraying", true, true);
        assertTrue(tg.contains("✨ AI Analyzed"));
        assertTrue(tg.contains("⚠️ What's happening:"));
        assertTrue(tg.contains("🩺 Potential impact:"));
        assertTrue(tg.contains("✅ What to do:"));

        String html = NotificationService.buildHtmlEmail(
                "បាត់ដំបង", "HIGH", "ភ្លៀង ៣៨.៥ ម.ម", "ផ្លូវរអិល", "ផ្អាកបាញ់ថ្នាំ", false, true);
        assertTrue(html.contains("#0D565D"));
        assertTrue(html.contains("✨ វិភាគដោយ AI"));
        assertTrue(html.contains("https://weather-forecast.seang.shop/advice"));
    }

    @Test void deterministicAnalyzerProducesThreePartBilingualAlertWithZeroAiCalls() {
        var analyzer = new AlertContentAnalyzer(null, new ObjectMapper());
        var res = analyzer.analyze(new AlertContentAnalyzer.AlertContext(
                "02", "Battambang", "បាត់ដំបង", "PRECIP_MM", 38.5, 35.0, "EXTREME", null, null
        ), false);
        assertFalse(res.aiAnalyzed());
        assertNotNull(res.happeningKh());
        assertNotNull(res.impactKh());
        assertNotNull(res.solutionKh());
        assertTrue(res.happeningEn().contains("Battambang"));
    }

    @Test void rejectsSecondDifferentEmailOrTelegramOnSameAccount() {
        var subs = mock(NotificationSubscriptionRepository.class);
        var logs = mock(NotificationLogRepository.class);
        var users = mock(UserRepository.class);
        var service = new NotificationService(subs, logs, users, mock(), mock(), mock(), mock());

        User user = User.builder().id(10L).email("first@gmail.com").telegramChatId("123456").build();
        when(users.findById(10L)).thenReturn(Optional.of(user));

        ApiException emailErr = assertThrows(ApiException.class, () ->
                service.subscribe(10L, new SubscriptionRequestDto("12", "EMAIL", "second@gmail.com", "en")));
        assertEquals(HttpStatus.CONFLICT, emailErr.getStatus());

        ApiException tgErr = assertThrows(ApiException.class, () ->
                service.subscribe(10L, new SubscriptionRequestDto("12", "TELEGRAM", "999999", "km")));
        assertEquals(HttpStatus.CONFLICT, tgErr.getStatus());
    }

    @Test void unsubscribeSafelyUnlinksOnlyWhenAnotherLoginMethodExists() {
        var subs = mock(NotificationSubscriptionRepository.class);
        var logs = mock(NotificationLogRepository.class);
        var users = mock(UserRepository.class);
        var service = new NotificationService(subs, logs, users, mock(), mock(), mock(), mock());

        // Account with BOTH email + telegram -> disconnecting Telegram unlinks telegramChatId
        var tgSub = rupp.co.weather.features.notification.domain.NotificationSubscription.builder()
                .id(1L).userId(20L).channel("TELEGRAM").target("170753").locationCode("12").active(true).build();
        var dualUser = User.builder().id(20L).email("u@gmail.com").telegramChatId("170753").build();
        when(subs.findById(1L)).thenReturn(Optional.of(tgSub));
        when(subs.findByUserIdAndActiveTrueOrderByCreatedAtDesc(20L)).thenReturn(java.util.List.of());
        when(users.findById(20L)).thenReturn(Optional.of(dualUser));

        service.unsubscribe(20L, false, 1L);
        assertNull(dualUser.getTelegramChatId());
        assertEquals("u@gmail.com", dualUser.getEmail());

        // Account with ONLY telegram (no email/phone) -> keeps telegramChatId so user isn't locked out
        var tgOnlySub = rupp.co.weather.features.notification.domain.NotificationSubscription.builder()
                .id(2L).userId(21L).channel("TELEGRAM").target("999111").locationCode("12").active(true).build();
        var tgOnlyUser = User.builder().id(21L).telegramChatId("999111").build();
        when(subs.findById(2L)).thenReturn(Optional.of(tgOnlySub));
        when(subs.findByUserIdAndActiveTrueOrderByCreatedAtDesc(21L)).thenReturn(java.util.List.of());
        when(users.findById(21L)).thenReturn(Optional.of(tgOnlyUser));

        service.unsubscribe(21L, false, 2L);
        assertEquals("999111", tgOnlyUser.getTelegramChatId());

        // Disconnecting Email alerts NEVER removes email from the user account
        var emailSub = rupp.co.weather.features.notification.domain.NotificationSubscription.builder()
                .id(3L).userId(22L).channel("EMAIL").target("keep@gmail.com").locationCode("12").active(true).build();
        var emailTgUser = User.builder().id(22L).email("keep@gmail.com").telegramChatId("555666").build();
        when(subs.findById(3L)).thenReturn(Optional.of(emailSub));
        when(subs.findByUserIdAndActiveTrueOrderByCreatedAtDesc(22L)).thenReturn(java.util.List.of());
        when(users.findById(22L)).thenReturn(Optional.of(emailTgUser));

        service.unsubscribe(22L, false, 3L);
        assertEquals("keep@gmail.com", emailTgUser.getEmail());
    }
}
