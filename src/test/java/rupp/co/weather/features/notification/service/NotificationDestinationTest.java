package rupp.co.weather.features.notification.service;

import org.junit.jupiter.api.Test;
import rupp.co.weather.common.exceptions.ApiException;
import static org.junit.jupiter.api.Assertions.assertThrows;

class NotificationDestinationTest {
    @Test void acceptsSingleRecipients() {
        NotificationService.validateTarget("EMAIL", "farmer+rice@example.org");
        NotificationService.validateTarget("TELEGRAM", "-100123456789");
    }

    @Test void rejectsListsAndInvalidIds() {
        for (String value : new String[]{"a@example.org,b@example.org", "x@example.org\r\nBcc:y@example.org", "invalid"}) {
            assertThrows(ApiException.class, () -> NotificationService.validateTarget("EMAIL", value));
        }
        assertThrows(ApiException.class, () -> NotificationService.validateTarget("TELEGRAM", "0"));
        assertThrows(ApiException.class, () -> NotificationService.validateTarget("TELEGRAM", "chat"));
    }
}
