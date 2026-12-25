package rupp.co.weather.features.ai.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import rupp.co.weather.config.SharedJobs;
import rupp.co.weather.features.ai.service.KnowledgeIngestionService;
import rupp.co.weather.features.ai.service.MinioStorageService;

import java.time.Duration;

/**
 * Automatically polls MinIO for PDFs uploaded externally (e.g. by a Python scraper)
 * and indexes new/updated PDFs into PostgreSQL pgvector.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KnowledgeSyncScheduler {

    private final KnowledgeIngestionService ingestionService;
    private final MinioStorageService minioStorageService;
    private final SharedJobs jobs;

    @Scheduled(cron = "${app.storage.minio.sync-cron:0 */15 * * * *}", zone = "Asia/Phnom_Penh")
    public void scheduledMinioPdfSync() {
        if (!minioStorageService.isEnabled()) {
            return;
        }
        jobs.run("knowledge", Duration.ofMinutes(5), ingestionService::syncFromMinio);
    }
}
