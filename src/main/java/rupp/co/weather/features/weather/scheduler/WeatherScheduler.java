package rupp.co.weather.features.weather.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import rupp.co.weather.config.SharedJobs;
import rupp.co.weather.features.alerts.service.AlertService;
import rupp.co.weather.features.weather.service.WeatherService;

import java.time.Duration;

/**
 * Scheduled background sync jobs for DataEF real-time weather/AQI/UV
 * and Open-Meteo province forecasts, automatic alert evaluation, plus daily retention cleanup.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WeatherScheduler {

    private final WeatherService weatherService;
    private final AlertService alertService;
    private final SharedJobs jobs;

    /** Another server copy may have fetched the new data. Drop what this copy keeps in memory and tell its open pages. */
    @Scheduled(initialDelay = 30_000, fixedDelay = 30_000)
    public void refreshAfterOtherCopies() {
        boolean weather = jobs.finishedElsewhere("weather");
        boolean aqi = jobs.finishedElsewhere("aqi");
        boolean uv = jobs.finishedElsewhere("uv");
        boolean forecast = jobs.finishedElsewhere("forecast");
        if (weather || aqi || uv || forecast) weatherService.refreshAfterOtherCopy(weather, forecast);
    }

    @Scheduled(cron = "${app.dataef.weather-sync-cron:0 */30 * * * *}", zone = "Asia/Phnom_Penh")
    public void syncWeather() {
        jobs.run("weather", Duration.ofMinutes(5), () -> {
            weatherService.syncAllProvincesWeather();
            int ruleAlerts = alertService.evaluateAllRules().size();
            int subAlerts = alertService.evaluateSubscribedLocations().size();
            log.info("Evaluated alerts after weather sync: {} rule alert(s), {} subscribed-location alert(s)", ruleAlerts, subAlerts);
        });
    }

    @Scheduled(cron = "${app.alerts.morning-briefing-cron:0 30 6 * * *}", zone = "Asia/Phnom_Penh")
    public void morningBriefing() {
        jobs.run("morning-briefing", Duration.ofMinutes(30), () ->
                log.info("Dispatched {} PRO/BUSINESS morning briefing(s)", alertService.sendDailyMorningBriefings()));
    }

    @Scheduled(cron = "${app.dataef.aqi-sync-cron:0 5 * * * *}", zone = "Asia/Phnom_Penh")
    public void syncAqi() {
        jobs.run("aqi", Duration.ofMinutes(5), () -> {
            if (weatherService.syncAllProvincesAqi() > 0) alertService.evaluateMetrics("PM25");
        });
    }

    @Scheduled(cron = "${app.dataef.uv-sync-cron:0 10 * * * *}", zone = "Asia/Phnom_Penh")
    public void syncUv() {
        jobs.run("uv", Duration.ofMinutes(5), () -> {
            if (weatherService.syncAllProvincesUv() > 0) alertService.evaluateMetrics("UV");
        });
    }

    @Scheduled(cron = "${app.dataef.forecast-sync-cron:0 15 */2 * * *}", zone = "Asia/Phnom_Penh")
    public void syncForecasts() {
        jobs.run("forecast", Duration.ofMinutes(5), weatherService::syncProvinceForecasts);
    }

    @Scheduled(cron = "0 0 2 * * *", zone = "Asia/Phnom_Penh")
    public void cleanupHistory() {
        jobs.run("cleanup", Duration.ofMinutes(5), () -> weatherService.cleanupOldSnapshots(90));
    }
}
