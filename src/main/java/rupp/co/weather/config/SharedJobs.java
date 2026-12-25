package rupp.co.weather.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** Several server copies start the same timed job together. The first one to take the lease runs it, the others skip it. */
@Slf4j
@Component
@RequiredArgsConstructor
public class SharedJobs {

    private final JdbcTemplate jdbc;
    private final UUID owner = UUID.randomUUID();
    private final Map<String, OffsetDateTime> seen = new ConcurrentHashMap<>();
    private final OffsetDateTime started = OffsetDateTime.now();

    /**
     * The lease lasts at least {@code hold} after the start, so a copy whose clock is a little behind does not run the
     * job again. It is renewed while the job works, and runs out by itself if this copy stops.
     */
    public boolean run(String job, Duration hold, Runnable work) {
        long seconds = hold.toSeconds();
        int taken = jdbc.update("""
                INSERT INTO job_leases AS l (job_name, owner, until_at) VALUES (?, ?, now() + make_interval(secs => ?))
                ON CONFLICT (job_name) DO UPDATE SET owner = EXCLUDED.owner, until_at = EXCLUDED.until_at
                WHERE l.until_at <= now()
                """, job, owner, seconds);
        if (taken != 1) {
            log.debug("Job {} is handled by another server copy", job);
            return false;
        }
        long begin = System.nanoTime();
        Thread renewal = Thread.startVirtualThread(() -> renew(job, seconds));
        try {
            work.run();
            var finished = jdbc.queryForObject("UPDATE job_leases SET finished_at = clock_timestamp() WHERE job_name = ? RETURNING finished_at",
                    Timestamp.class, job);
            if (finished != null) seen.put(job, finished.toInstant().atOffset(java.time.ZoneOffset.UTC));
            return true;
        } finally {
            renewal.interrupt();
            long left = Math.max(0, seconds - TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - begin));
            jdbc.update("UPDATE job_leases SET until_at = now() + make_interval(secs => ?) WHERE job_name = ? AND owner = ?", left, job, owner);
        }
    }

    /** True once for every run that another copy finished since the last call. */
    public boolean finishedElsewhere(String job) {
        var rows = jdbc.queryForList("SELECT finished_at FROM job_leases WHERE job_name = ? AND finished_at IS NOT NULL", Timestamp.class, job);
        if (rows.isEmpty()) return false;
        OffsetDateTime finished = rows.getFirst().toInstant().atOffset(java.time.ZoneOffset.UTC);
        if (!finished.isAfter(seen.getOrDefault(job, started))) return false;
        seen.put(job, finished);
        return true;
    }

    private void renew(String job, long seconds) {
        try {
            while (true) {
                Thread.sleep(Duration.ofSeconds(Math.max(1, seconds / 3)));
                jdbc.update("UPDATE job_leases SET until_at = now() + make_interval(secs => ?) WHERE job_name = ? AND owner = ?", seconds, job, owner);
            }
        } catch (InterruptedException done) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException ex) {
            log.warn("Could not renew job {} ({})", job, ex.getClass().getSimpleName());
        }
    }
}
