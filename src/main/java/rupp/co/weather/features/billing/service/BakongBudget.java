package rupp.co.weather.features.billing.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import rupp.co.weather.features.billing.config.BakongProperties;

import java.time.Duration;
import java.time.LocalDate;

import static rupp.co.weather.features.weather.service.ForecastQuality.CAMBODIA;

/** Bakong allows a fixed number of requests a day for the whole shop, so every request must be taken from here first. */
@Component
@RequiredArgsConstructor
public class BakongBudget {

    private final JdbcTemplate jdbc;
    private final BakongProperties properties;

    /** One fifth of the day is kept for buyers who press "I have paid". */
    boolean take(boolean buyerAsked) {
        int limit = properties.getDailyRequestLimit();
        LocalDate today = LocalDate.now(CAMBODIA);
        return jdbc.update("""
                UPDATE bakong_budget SET used = CASE WHEN day = ? THEN used + 1 ELSE 1 END, day = ?, last_at = now()
                WHERE id = 1 AND (blocked_until IS NULL OR blocked_until <= now())
                  AND (last_at IS NULL OR last_at <= now() - make_interval(secs => ?))
                  AND (day <> ? OR used < ?)
                """, today, today, properties.getRequestGapSeconds(), today, buyerAsked ? limit : limit - limit / 5) == 1;
    }

    /** A second request that belongs to one already taken. */
    void addOne() {
        jdbc.update("UPDATE bakong_budget SET used = used + 1 WHERE id = 1");
    }

    void pause(Duration time, boolean limitReached) {
        jdbc.update("UPDATE bakong_budget SET blocked_until = now() + make_interval(secs => ?), limit_reached = limit_reached OR ? WHERE id = 1",
                time.toSeconds(), limitReached);
    }

    /** Bakong answered normally, so an earlier limit is over. */
    void answered() {
        jdbc.update("UPDATE bakong_budget SET limit_reached = FALSE WHERE id = 1 AND limit_reached");
    }

    /** Bakong's last word was that the limit is reached. It stays true after the pause until Bakong answers normally. */
    boolean limitReached() {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT limit_reached FROM bakong_budget WHERE id = 1", Boolean.class));
    }

    /** True while Bakong gives no answer: the limit is reached, or a request failed a moment ago. */
    boolean closed() {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT limit_reached OR blocked_until > now() OR (day = ? AND used >= ?) FROM bakong_budget WHERE id = 1
                """, Boolean.class, LocalDate.now(CAMBODIA), properties.getDailyRequestLimit()));
    }

    /** True while nobody can ask Bakong because the requests of the day are used up. */
    boolean usedUp() {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT (limit_reached AND blocked_until > now()) OR (day = ? AND used >= ?) FROM bakong_budget WHERE id = 1
                """, Boolean.class, LocalDate.now(CAMBODIA), properties.getDailyRequestLimit()));
    }
}
