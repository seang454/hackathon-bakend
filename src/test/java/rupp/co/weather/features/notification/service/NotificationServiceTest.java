package rupp.co.weather.features.notification.service;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NotificationServiceTest {
    @Test void retryIsBounded() {
        assertTrue(NotificationService.retry("FAILED", 1));
        assertTrue(NotificationService.retry("SKIPPED", 3));
        assertFalse(NotificationService.retry("FAILED", 4));
        assertFalse(NotificationService.retry("SENT", 1));
    }
}
