package rupp.co.weather.features.weather.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import rupp.co.weather.features.alerts.service.AlertService;
import rupp.co.weather.features.weather.service.WeatherService;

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

    @Scheduled(cron = "${app.dataef.weather-sync-cron:0 */30 * * * *}", zone = "Asia/Phnom_Penh")
    public void syncWeather() {
        weatherService.syncAllProvincesWeather();
        int ruleAlerts = alertService.evaluateAllRules().size();
        int subAlerts = alertService.evaluateSubscribedLocations().size();
        log.info("Evaluated alerts after weather sync: {} rule alert(s), {} subscribed-location alert(s)", ruleAlerts, subAlerts);
    }

    @Scheduled(cron = "${app.alerts.morning-briefing-cron:0 30 6 * * *}", zone = "Asia/Phnom_Penh")
    public void morningBriefing() {
        int sent = alertService.sendDailyMorningBriefings();
        log.info("Dispatched {} PRO/BUSINESS morning briefing(s)", sent);
    }

    @Scheduled(cron = "${app.dataef.aqi-sync-cron:0 5 * * * *}", zone = "Asia/Phnom_Penh")
    public void syncAqi() {
        if (weatherService.syncAllProvincesAqi() > 0) alertService.evaluateMetrics("PM25");
    }

    @Scheduled(cron = "${app.dataef.uv-sync-cron:0 10 * * * *}", zone = "Asia/Phnom_Penh")
    public void syncUv() {
        if (weatherService.syncAllProvincesUv() > 0) alertService.evaluateMetrics("UV");
    }

    @Scheduled(cron = "${app.dataef.forecast-sync-cron:0 15 */2 * * *}", zone = "Asia/Phnom_Penh")
    public void syncForecasts() {
        weatherService.syncProvinceForecasts();
    }

    @Scheduled(cron = "0 0 2 * * *", zone = "Asia/Phnom_Penh")
    public void cleanupHistory() {
        weatherService.cleanupOldSnapshots(90);
    }
}
