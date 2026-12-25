package rupp.co.weather.features.cropdata;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import rupp.co.weather.config.SharedJobs;

import java.time.Duration;

/** WFP publishes about every three months and FAO once a year, so asking more often would tell nothing new. */
@Component
@Profile("!test")
@RequiredArgsConstructor
public class CropDataScheduler {

    private final CropDataImporter importer;
    private final CropNumberService numbers;
    private final SharedJobs jobs;

    /** The first market prices should not have to wait until Monday. */
    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        if (numbers.neverChecked(CropDataImporter.WFP)) Thread.startVirtualThread(this::marketPrices);
    }

    @Scheduled(cron = "${app.crop-data.wfp-cron}", zone = "Asia/Phnom_Penh")
    public void marketPrices() {
        jobs.run("crop-market-prices", Duration.ofMinutes(10), importer::importMarketPrices);
    }

    @Scheduled(cron = "${app.crop-data.faostat-cron}", zone = "Asia/Phnom_Penh")
    public void averages() {
        jobs.run("crop-averages", Duration.ofMinutes(10), importer::checkAverages);
    }
}
