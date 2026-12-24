package rupp.co.weather.features.notification.service;

import org.junit.jupiter.api.Test;
import rupp.co.weather.features.alerts.service.AlertContentAnalyzer;
import tools.jackson.databind.ObjectMapper;

import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.*;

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
}
