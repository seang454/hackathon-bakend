package rupp.co.weather.features.billing.client;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import rupp.co.weather.features.billing.config.BakongProperties;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Generates Bakong KHQR strings (EMVCo + CRC-16) locally and verifies payments
 * via Bakong Open API (either directly or through a Cambodia proxy using X-Proxy-Key).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BakongClient {

    private final RestClient externalRestClient;
    private final BakongProperties properties;

    /**
     * Field 99 holds the creation and end time in milliseconds. Bakong's own SDK (bakong-khqr 1.0.20) refuses a QR
     * that has an amount but no end time.
     */
    public String generateKhqr(double amount, String currency, String billNumber, Instant createdAt, Instant qrExpiresAt) {
        String accountId = (properties.getAccountId() == null || properties.getAccountId().isBlank())
                ? "demo_merchant@aclb" : properties.getAccountId().trim();
        String currencyCode = "KHR".equalsIgnoreCase(currency) ? "116" : "840";
        String amountStr = "KHR".equalsIgnoreCase(currency)
                ? String.format(Locale.US, "%.0f", amount)
                : String.format(Locale.US, "%.2f", amount);

        String merchantAccount = tlv("00", accountId);
        String additionalData = tlv("01", billNumber);

        String payloadWithoutCrc =
                tlv("00", "01") +                          // Payload Format Indicator
                tlv("01", "12") +                          // Dynamic QR
                tlv("29", merchantAccount) +               // Bakong Individual Account
                tlv("52", "5999") +                        // Merchant Category Code
                tlv("53", currencyCode) +                  // Currency (840=USD, 116=KHR)
                tlv("54", amountStr) +                     // Amount
                tlv("58", "KH") +                          // Country Code
                tlv("59", trimMax(properties.getMerchantName(), 25)) +
                tlv("60", trimMax(properties.getMerchantCity(), 15)) +
                tlv("62", additionalData) +
                tlv("99", tlv("00", String.valueOf(createdAt.toEpochMilli())) + tlv("01", String.valueOf(qrExpiresAt.toEpochMilli()))) +
                "6304";

        return payloadWithoutCrc + crc16Ccitt(payloadWithoutCrc);
    }

    public String md5Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to compute MD5", ex);
        }
    }

    public JsonNode checkTransactionByMd5(String md5) {
        return post("/v1/check_transaction_by_md5", Map.of("md5", md5));
    }

    /** One request for up to 50 payments. */
    public JsonNode checkTransactionsByMd5(List<String> md5s) {
        return post("/v1/check_transaction_by_md5_list", md5s);
    }

    private JsonNode post(String path, Object body) {
        if (!properties.isEnabled() || properties.getToken() == null || properties.getToken().isBlank()) {
            log.info("Bakong API disabled or token empty — skipping live check");
            return null;
        }

        String url = properties.resolveBaseUrl() + path;
        var spec = externalRestClient
                .post()
                .uri(url)
                .contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.getToken().trim());

        if (properties.isProxyMode()) {
            if (properties.getProxyApiKey() != null && !properties.getProxyApiKey().isBlank()) {
                spec = spec.header("X-Proxy-Key", properties.getProxyApiKey().trim());
            }
            if (properties.getRelayKey() != null && !properties.getRelayKey().isBlank()) {
                spec = spec.header("X-Relay-Key", properties.getRelayKey().trim());
            }
            if (properties.getGatewaySecret() != null && !properties.getGatewaySecret().isBlank()) {
                spec = spec.header("X-Gateway-Secret", properties.getGatewaySecret().trim());
            }
        }

        return spec.body(body)
                .retrieve()
                .body(JsonNode.class);
    }

    private String tlv(String tag, String value) {
        String v = value == null ? "" : value;
        return tag + String.format("%02d", v.length()) + v;
    }

    private String trimMax(String value, int maxLen) {
        if (value == null) return "";
        String clean = value.trim();
        return clean.length() <= maxLen ? clean : clean.substring(0, maxLen);
    }

    private String crc16Ccitt(String input) {
        int crc = 0xFFFF;
        for (byte b : input.getBytes(StandardCharsets.UTF_8)) {
            crc ^= (b & 0xFF) << 8;
            for (int i = 0; i < 8; i++) {
                if ((crc & 0x8000) != 0) {
                    crc = ((crc << 1) ^ 0x1021) & 0xFFFF;
                } else {
                    crc = (crc << 1) & 0xFFFF;
                }
            }
        }
        return String.format("%04X", crc);
    }
}
