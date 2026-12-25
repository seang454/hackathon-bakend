package rupp.co.weather.features.location.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import rupp.co.weather.config.SharedJobs;
import rupp.co.weather.features.location.config.DataEfLocationProperties;
import rupp.co.weather.features.location.repository.ProvinceRepository;
import rupp.co.weather.features.location.service.LocationSyncService;

import java.time.Duration;

/**
 * Triggers initial async DataEF location sync if PostgreSQL is empty,
 * plus a monthly scheduled refresh.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LocationScheduler {

    private final DataEfLocationProperties properties;
    private final ProvinceRepository provinceRepository;
    private final LocationSyncService syncService;
    private final SharedJobs jobs;

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        if (!properties.isSyncOnStartup()) {
            return;
        }
        if (provinceRepository.count() == 0) {
            log.info("Provinces table is empty — starting async DataEF location sync...");
            syncService.syncFromDataEfAsync();
        } else {
            log.info("Locations already present in PostgreSQL ({} provinces) — skipping startup sync.",
                    provinceRepository.count());
        }
    }

    @Scheduled(cron = "${app.dataef.location-sync-cron:0 0 3 1 * *}", zone = "Asia/Phnom_Penh")
    public void scheduledMonthlySync() {
        log.info("Running scheduled monthly DataEF location sync...");
        jobs.run("locations", Duration.ofMinutes(30), syncService::syncFromDataEf);
    }
}
