package rupp.co.weather.common.resilience;

import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Lightweight thread-safe Circuit Breaker (CLOSED -> OPEN -> HALF_OPEN)
 * protecting external HTTP clients (DataEF, Open-Meteo, Gemini).
 */
@Slf4j
public class CircuitBreaker {

    public enum State { CLOSED, OPEN, HALF_OPEN }

    private final String name;
    private final int failureThreshold;
    private final Duration openDuration;

    private final AtomicReference<State> state = new AtomicReference<>(State.CLOSED);
    private final AtomicInteger consecutiveFailures = new AtomicInteger(0);
    private volatile Instant openedAt = Instant.EPOCH;

    public CircuitBreaker(String name, int failureThreshold, Duration openDuration) {
        this.name = name;
        this.failureThreshold = failureThreshold;
        this.openDuration = openDuration;
    }

    public <T> T execute(Supplier<T> supplier) {
        State current = evaluateState();
        if (current == State.OPEN) {
            throw new CircuitBreakerOpenException("Circuit breaker '" + name + "' is OPEN — fast-failing to fallback");
        }
        try {
            T result = supplier.get();
            onSuccess();
            return result;
        } catch (RuntimeException ex) {
            onFailure();
            throw ex;
        }
    }

    public State getState() {
        return evaluateState();
    }

    public int getConsecutiveFailures() {
        return consecutiveFailures.get();
    }

    private State evaluateState() {
        State s = state.get();
        if (s == State.OPEN && Instant.now().isAfter(openedAt.plus(openDuration))) {
            if (state.compareAndSet(State.OPEN, State.HALF_OPEN)) {
                log.info("Circuit breaker '{}' transitioned OPEN -> HALF_OPEN", name);
            }
            return state.get();
        }
        return s;
    }

    private void onSuccess() {
        consecutiveFailures.set(0);
        if (state.getAndSet(State.CLOSED) != State.CLOSED) {
            log.info("Circuit breaker '{}' recovered -> CLOSED", name);
        }
    }

    private void onFailure() {
        int failures = consecutiveFailures.incrementAndGet();
        if (state.get() == State.HALF_OPEN || failures >= failureThreshold) {
            openedAt = Instant.now();
            if (state.getAndSet(State.OPEN) != State.OPEN) {
                log.warn("Circuit breaker '{}' tripped -> OPEN for {}s after {} failure(s)",
                        name, openDuration.toSeconds(), failures);
            }
        }
    }

    public static class CircuitBreakerOpenException extends RuntimeException {
        public CircuitBreakerOpenException(String message) {
            super(message);
        }
    }
}
