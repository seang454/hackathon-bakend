package rupp.co.weather.common.resilience;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CircuitBreakerTest {

    @Test
    void opensAfterThresholdAndRecoversAfterCooldown() throws InterruptedException {
        CircuitBreaker cb = new CircuitBreaker("test-api", 2, Duration.ofMillis(50));
        assertEquals(CircuitBreaker.State.CLOSED, cb.getState());

        assertThrows(RuntimeException.class, () -> cb.execute(() -> { throw new RuntimeException("fail 1"); }));
        assertEquals(CircuitBreaker.State.CLOSED, cb.getState());

        assertThrows(RuntimeException.class, () -> cb.execute(() -> { throw new RuntimeException("fail 2"); }));
        assertEquals(CircuitBreaker.State.OPEN, cb.getState());

        // Fast-fails while OPEN without executing supplier
        assertThrows(CircuitBreaker.CircuitBreakerOpenException.class, () -> cb.execute(() -> "should-not-run"));

        Thread.sleep(70);
        assertEquals(CircuitBreaker.State.HALF_OPEN, cb.getState());

        String ok = cb.execute(() -> "recovered");
        assertEquals("recovered", ok);
        assertEquals(CircuitBreaker.State.CLOSED, cb.getState());
    }
}
