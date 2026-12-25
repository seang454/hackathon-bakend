package rupp.co.weather.features.alerts.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import rupp.co.weather.features.alerts.repository.WeatherAlertRepository;
import rupp.co.weather.features.alerts.safety.AlertSafetyProperties;
import rupp.co.weather.features.alerts.service.AlertContentAnalyzer.Explanation;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import static rupp.co.weather.features.weather.service.ForecastQuality.CAMBODIA;

/**
 * Asks the AI for the explanation below a public alert: once per alert, shared by everybody there, and never
 * counted against a user's own AI questions. The alert is already saved and queued; whatever goes wrong here,
 * it is still sent, without the explanation.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AlertExplainer {

    private static final int AT_ONCE = 4;
    private static final long TIMEOUT_SECONDS = 30;

    private final JdbcTemplate jdbc;
    private final WeatherAlertRepository alerts;
    private final AlertContentAnalyzer analyzer;
    private final AlertSafetyProperties properties;
    private final Semaphore slots = new Semaphore(AT_ONCE);

    /** Only claims work here. The AI is called on other threads, so a slow answer cannot hold up scheduled jobs. */
    @Scheduled(fixedDelay = 3000)
    public void explainPending() {
        while (slots.tryAcquire()) {
            Long id = null;
            try {
                id = claim();
            } finally {
                if (id == null) slots.release();
            }
            if (id == null) return;
            long alertId = id;
            Thread.ofVirtual().name("alert-explainer").start(() -> {
                try {
                    explain(alertId);
                } finally {
                    slots.release();
                }
            });
        }
    }

    private Long claim() {
        List<Long> claimed = jdbc.queryForList("""
                UPDATE weather_alerts SET explanation_state = 'ASKING', explanation_asked_at = now()
                WHERE id = (SELECT id FROM weather_alerts WHERE explanation_state = 'PENDING' AND active
                            ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED)
                  AND (SELECT count(*) FROM weather_alerts WHERE explanation_asked_at >= ?) < ?
                RETURNING id""", Long.class, startOfDay(), properties.getAiExplanationDailyMax());
        if (!claimed.isEmpty()) return claimed.getFirst();
        // Closed alerts, or today's maximum is used: release the waiting messages now.
        int without = jdbc.update("""
                UPDATE weather_alerts SET explanation_state = 'NONE' WHERE explanation_state = 'PENDING'
                  AND (NOT active OR (SELECT count(*) FROM weather_alerts WHERE explanation_asked_at >= ?) >= ?)""",
                startOfDay(), properties.getAiExplanationDailyMax());
        if (without > 0) log.warn("alert_explanation_skipped alerts={} reason=DAILY_MAX_OR_CLOSED", without);
        return null;
    }

    void explain(long alertId) {
        Optional<Explanation> answer = Optional.empty();
        try {
            var task = new FutureTask<>(() -> alerts.findById(alertId).flatMap(analyzer::explain));
            Thread asking = Thread.ofVirtual().start(task);
            try {
                answer = task.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } finally {
                asking.interrupt();
            }
        } catch (Exception unavailable) {
            Throwable cause = unavailable.getCause() == null ? unavailable : unavailable.getCause();
            log.warn("alert_explanation_unavailable alert={} error={}", alertId, cause.getClass().getSimpleName());
        }
        // Not ASKING any more means the alert changed while the AI was writing, so the text no longer belongs to it.
        jdbc.update("UPDATE weather_alerts SET explanation_state = ?, explanation_en = ?, explanation_kh = ? WHERE id = ? AND explanation_state = 'ASKING'",
                answer.isPresent() ? "READY" : "NONE", answer.map(Explanation::en).orElse(null), answer.map(Explanation::kh).orElse(null), alertId);
    }

    private static OffsetDateTime startOfDay() {
        return LocalDate.now(CAMBODIA).atStartOfDay(CAMBODIA).toOffsetDateTime();
    }
}
