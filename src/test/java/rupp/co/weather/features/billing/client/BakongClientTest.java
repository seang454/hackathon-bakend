package rupp.co.weather.features.billing.client;

import org.junit.jupiter.api.Test;
import rupp.co.weather.features.billing.config.BakongProperties;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The same rules as the checker in Bakong's SDK (bakong-khqr 1.0.20). */
class BakongClientTest {

    private static final Instant CREATED = Instant.ofEpochMilli(1798178000000L);
    private static final Instant END = CREATED.plusSeconds(300);

    private static Map<String, String> fields(String text) {
        var result = new LinkedHashMap<String, String>();
        for (int i = 0; i < text.length(); ) {
            int length = Integer.parseInt(text.substring(i + 2, i + 4));
            assertNull(result.put(text.substring(i, i + 2), text.substring(i + 4, i + 4 + length)), "field used twice");
            i += 4 + length;
        }
        return result;
    }

    private static String qr(double amount, String currency) {
        var settings = new BakongProperties();
        settings.setAccountId("test_shop@aclb");
        return new BakongClient(null, settings).generateKhqr(amount, currency, "CW-1234ABCD", CREATED, END);
    }

    @Test void aQrWithAnAmountCarriesItsCreationAndEndTime() {
        var qr = fields(qr(2.99, "USD"));
        assertEquals(List.of("00", "01", "29", "52", "53", "54", "58", "59", "60", "62", "99", "63"), List.copyOf(qr.keySet()));
        assertEquals("12", qr.get("01"));
        assertEquals("2.99", qr.get("54"));
        assertEquals(Map.of("00", "test_shop@aclb"), fields(qr.get("29")));
        assertEquals(Map.of("00", "1798178000000", "01", "1798178300000"), fields(qr.get("99")));
        assertEquals("12300", fields(qr(12300, "KHR")).get("54"));
    }

    /** 29B1 is the published CRC-16/CCITT-FALSE result for "123456789". */
    @Test void theChecksumCoversTheEndTime() {
        assertEquals("29B1", crc("123456789"));
        String qr = qr(2.99, "USD");
        assertEquals(crc(qr.substring(0, qr.length() - 4)), qr.substring(qr.length() - 4));
    }

    private static String crc(String text) {
        int crc = 0xFFFF;
        for (char c : text.toCharArray()) {
            for (int bit = 7; bit >= 0; bit--) {
                boolean flip = ((crc >> 15) & 1) != ((c >> bit) & 1);
                crc = (crc << 1) & 0xFFFF;
                if (flip) crc ^= 0x1021;
            }
        }
        return "%04X".formatted(crc);
    }
}
