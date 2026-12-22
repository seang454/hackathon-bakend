package rupp.co.weather.common.resilience;

import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.time.Instant;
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

    private State state = State.CLOSED;
    private int failures;
    private long generation;
    private boolean probing;
    private Instant retryAt = Instant.EPOCH;

    public CircuitBreaker(String name, int failureThreshold, Duration openDuration) {
        this.name = name;
        this.failureThreshold = failureThreshold;
        this.openDuration = openDuration;
    }

    public <T> T execute(Supplier<T> supplier) {
        long ticket;
        synchronized (this) {
            if (getState() == State.OPEN || probing) {
                throw new CircuitBreakerOpenException("Circuit unavailable: " + name);
            }
            probing = state == State.HALF_OPEN;
            ticket = generation;
        }
        // Never hold the state lock across network I/O.
        boolean succeeded = false;
        boolean cancelled = false;
        try {
            T result = supplier.get();
            succeeded = true;
            return result;
        } catch (java.util.concurrent.CancellationException ex) {
            cancelled = true;
            throw ex;
        } finally {
            finish(ticket, succeeded, cancelled);
        }
    }

    public synchronized State getState() {
        if (state == State.OPEN && !Instant.now().isBefore(retryAt)) state = State.HALF_OPEN;
        return state;
    }

    public synchronized int getConsecutiveFailures() {
        return failures;
    }

    private synchronized void finish(long ticket, boolean succeeded, boolean cancelled) {
        if (ticket != generation) return;
        probing = false;
        if (cancelled) return;
        if (succeeded) {
            state = State.CLOSED;
            failures = 0;
        } else if (++failures >= failureThreshold || state == State.HALF_OPEN) {
            generation++;
            state = State.OPEN;
            retryAt = Instant.now().plus(openDuration);
            log.warn("Circuit {} open for {}s", name, openDuration.toSeconds());
        }
    }

    public static class CircuitBreakerOpenException extends RuntimeException {
        public CircuitBreakerOpenException(String message) {
            super(message);
        }
    }
}
