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
}
