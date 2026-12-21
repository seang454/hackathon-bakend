package rupp.co.weather.features.billing.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Bakong KHQR properties supporting Direct, Cambodia Relay/Proxy, Test Price, and Mock Mode.
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "app.billing.bakong")
public class BakongProperties {

    private boolean enabled = false;
    private String mode = "direct"; // direct | proxy
    private String directUrl = "https://api-bakong.nbc.gov.kh";
    private String proxyUrl = "";
    private String proxyApiKey = "";
    private String gatewayUrl = "https://bakong-relay.seang.shop";
    private String gatewaySecret = "";
    private String relayKey = "";
    private boolean nbcApiMode = true;
    private String token = "";
    private String accountId = "sim_pengseang@aclb";
    private String merchantName = "Cambodia Weather";
    private String merchantCity = "Phnom Penh";
    private String currency = "USD";
    private int qrExpirationMinutes = 5;
    private int paymentPendingWindowMinutes = 1440;
    private long pollIntervalMs = 3000;
    private boolean testMode = false;
    private double testPrice = 0.01;
    private boolean mockMode = true;

    public boolean isProxyMode() {
        return "proxy".equalsIgnoreCase(mode);
    }

    public String resolveBaseUrl() {
        if (isProxyMode()) {
            if (proxyUrl != null && !proxyUrl.isBlank()) {
                return proxyUrl.trim();
            }
            if (gatewayUrl != null && !gatewayUrl.isBlank()) {
                return gatewayUrl.trim();
            }
        }
        return directUrl.trim();
    }
}
