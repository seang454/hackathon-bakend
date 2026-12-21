package rupp.co.weather.features.weather.client;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import rupp.co.weather.common.resilience.CircuitBreakerRegistry;
import tools.jackson.databind.JsonNode;

/**
 * Calls DataEF real-time endpoints for Cambodia's 25 provinces (/weather, /aqi, /uv).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataEfClient {

    private static final int MAX_ATTEMPTS = 3;

    private final RestClient dataEfRestClient;
    private final CircuitBreakerRegistry circuitBreakerRegistry;

    public JsonNode getRealtimeWeather(String weatherApiProvince) {
        return circuitBreakerRegistry.getOrCreate("dataef")
                .execute(() -> fetchWithRetry("/api/v1/realtime-api/weather?province={province}", weatherApiProvince));
    }

    public JsonNode getRealtimeAqi(String weatherApiProvince) {
        return circuitBreakerRegistry.getOrCreate("dataef")
                .execute(() -> fetchWithRetry("/api/v1/realtime-api/aqi?province={province}", weatherApiProvince));
    }

    public JsonNode getRealtimeUv(String weatherApiProvince) {
        return circuitBreakerRegistry.getOrCreate("dataef")
                .execute(() -> fetchWithRetry("/api/v1/realtime-api/uv?province={province}", weatherApiProvince));
    }

    private JsonNode fetchWithRetry(String uriTemplate, String province) {
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                return dataEfRestClient.get()
                        .uri(uriTemplate, province)
                        .retrieve()
                        .body(JsonNode.class);
            } catch (HttpStatusCodeException ex) {
                int status = ex.getStatusCode().value();
                if ((status == 429 || status >= 500) && attempt < MAX_ATTEMPTS) {
                    long waitMs = parseRetryAfterMs(ex, 2_000L * attempt);
                    log.warn("DataEF HTTP {} for {} ({}) — retrying in {} ms ({}/{})",
                            status, uriTemplate, province, waitMs, attempt, MAX_ATTEMPTS);
                    sleepQuietly(waitMs);
                    continue;
                }
                throw ex;
            } catch (ResourceAccessException ex) {
                if (attempt < MAX_ATTEMPTS) {
                    long waitMs = 2_000L * attempt;
                    log.warn("DataEF network timeout for {} ({}) — retrying in {} ms ({}/{})",
                            uriTemplate, province, waitMs, attempt, MAX_ATTEMPTS);
                    sleepQuietly(waitMs);
                    continue;
                }
                throw ex;
            }
        }
        return null;
    }

    private long parseRetryAfterMs(HttpStatusCodeException ex, long fallbackMs) {
        if (ex.getResponseHeaders() != null) {
            String retryAfter = ex.getResponseHeaders().getFirst("Retry-After");
            if (retryAfter != null && retryAfter.matches("\\d+")) {
                return Math.min(30_000L, Long.parseLong(retryAfter) * 1000L);
            }
        }
        return Math.min(30_000L, fallbackMs);
    }

    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
