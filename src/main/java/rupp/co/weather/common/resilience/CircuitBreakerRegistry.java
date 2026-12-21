package rupp.co.weather.common.resilience;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry of named CircuitBreakers for external API providers.
 */
@Component
public class CircuitBreakerRegistry {

    private final Map<String, CircuitBreaker> breakers = new ConcurrentHashMap<>();

    public CircuitBreaker getOrCreate(String name) {
        return breakers.computeIfAbsent(name,
                n -> new CircuitBreaker(n, 5, Duration.ofSeconds(60)));
    }

    public Map<String, String> snapshotStates() {
        Map<String, String> result = new LinkedHashMap<>();
        breakers.forEach((k, v) -> result.put(k, v.getState().name()));
        return result;
    }
}
