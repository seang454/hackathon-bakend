package rupp.co.weather.features.alerts.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import rupp.co.weather.common.cleaning.DataCleaner;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.alerts.domain.AlertRule;
import rupp.co.weather.features.alerts.domain.WeatherAlert;
import rupp.co.weather.features.alerts.dto.AlertRuleRequestDto;
import rupp.co.weather.features.alerts.dto.FloodRiskDto;
import rupp.co.weather.features.alerts.repository.AlertRuleRepository;
import rupp.co.weather.features.alerts.repository.WeatherAlertRepository;
import rupp.co.weather.features.location.dto.LocationSearchResultDto;
import rupp.co.weather.features.location.service.LocationService;
import rupp.co.weather.features.notification.service.NotificationService;
import rupp.co.weather.features.weather.dto.CurrentWeatherDto;
import rupp.co.weather.features.weather.dto.ForecastDto;
import rupp.co.weather.features.weather.service.WeatherService;
import tools.jackson.databind.JsonNode;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Evaluates weather threshold rules, dispatches Telegram/Email notifications,
 * and monitors Mekong / Tonle Sap flood risk using Open-Meteo GloFAS discharge.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AlertService {

    private final AlertRuleRepository ruleRepository;
    private final WeatherAlertRepository alertRepository;
    private final LocationService locationService;
    private final WeatherService weatherService;
    private final NotificationService notificationService;

    public AlertRule createRule(Long userId, AlertRuleRequestDto req) {
        String code = DataCleaner.normalizeAdminCode(req.locationCode());
        if (code == null) {
            throw ApiException.badRequest("Invalid locationCode: " + req.locationCode());
        }
        String metric = req.metric().trim().toUpperCase();
        String severity = (req.severity() == null || req.severity().isBlank())
                ? "HIGH" : req.severity().trim().toUpperCase();

        return ruleRepository.save(AlertRule.builder()
                .userId(userId)
                .locationCode(code)
                .metric(metric)
                .threshold(req.threshold())
                .severity(severity)
                .active(true)
                .createdAt(OffsetDateTime.now())
                .build());
    }

    public List<AlertRule> listActiveRules(Long userId, boolean isAdmin) {
        if (isAdmin) {
            return ruleRepository.findByActiveTrueOrderByIdAsc();
        }
        return ruleRepository.findVisibleForUser(userId);
    }

    public void deleteRule(Long userId, boolean isAdmin, Long id) {
        AlertRule rule = ruleRepository.findById(id)
                .orElseThrow(() -> ApiException.notFound("Alert rule not found: " + id));
        if (!isAdmin && (rule.getUserId() == null || !rule.getUserId().equals(userId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You do not have permission to delete this alert rule");
        }
        rule.setActive(false);
        ruleRepository.save(rule);
    }

    public List<WeatherAlert> listActiveAlerts(String locationCode) {
        if (locationCode != null && !locationCode.isBlank()) {
            String code = DataCleaner.normalizeAdminCode(locationCode);
            return alertRepository.findTop20ByLocationCodeAndActiveTrueOrderByTriggeredAtDesc(code);
        }
        return alertRepository.findTop50ByActiveTrueOrderByTriggeredAtDesc();
    }

    public List<WeatherAlert> evaluateAllRules() {
        List<AlertRule> rules = ruleRepository.findByActiveTrueOrderByIdAsc();
        List<WeatherAlert> triggered = new ArrayList<>();

        for (AlertRule rule : rules) {
            try {
                CurrentWeatherDto current = weatherService.getCurrentWeather(rule.getLocationCode());
                Double observed = extractMetric(current, rule.getMetric());
                if (observed != null && observed >= rule.getThreshold()) {
                    OffsetDateTime cooldownCutoff = OffsetDateTime.now().minusHours(3);
                    if (alertRepository.existsByLocationCodeAndMetricAndTriggeredAtAfter(
                            rule.getLocationCode(), rule.getMetric(), cooldownCutoff)) {
                        continue; // Cooldown active — prevent repeated alert spam
                    }
                    String msgEn = String.format("[%s] %s alert in %s: observed %.1f (threshold %.1f)",
                            rule.getSeverity(), rule.getMetric(), current.locationNameEn(), observed, rule.getThreshold());
                    String msgKh = String.format("[%s] ការព្រមាន %s នៅ %s៖ តម្លៃបច្ចុប្បន្ន %.1f (កម្រិត %.1f)",
                            rule.getSeverity(), rule.getMetric(), current.locationNameKh(), observed, rule.getThreshold());

                    WeatherAlert alert = alertRepository.save(WeatherAlert.builder()
                            .locationCode(rule.getLocationCode())
                            .metric(rule.getMetric())
                            .observedValue(observed)
                            .threshold(rule.getThreshold())
                            .severity(rule.getSeverity())
                            .messageEn(msgEn)
                            .messageKh(msgKh)
                            .triggeredAt(OffsetDateTime.now())
                            .active(true)
                            .build());
                    triggered.add(alert);
                    notificationService.notifyLocationSubscribers(rule.getLocationCode(), msgEn, msgKh);
                }
            } catch (Exception ex) {
                log.warn("Failed evaluating alert rule {}: {}", rule.getId(), ex.getMessage());
            }
        }
        return triggered;
    }

    public FloodRiskDto getFloodRisk(String code) {
        LocationSearchResultDto loc = locationService.getByCode(code);
        JsonNode flood = weatherService.getFloodForecast(loc.code());
        ForecastDto forecast = weatherService.getForecast(loc.code());

        Double currentDischarge = null;
        Double peak7d = null;
        JsonNode discharges = flood != null && flood.has("daily") ? flood.get("daily").get("river_discharge") : null;
        if (discharges != null && discharges.isArray()) {
            int limit = Math.min(7, discharges.size());
            for (int i = 0; i < limit; i++) {
                JsonNode n = discharges.get(i);
                if (n != null && n.isNumber()) {
                    double val = n.asDouble();
                    if (currentDischarge == null) currentDischarge = val;
                    if (peak7d == null || val > peak7d) peak7d = val;
                }
            }
        }

        double total7dRain = 0.0;
        JsonNode daily = forecast.forecast() != null ? forecast.forecast().get("daily") : null;
        JsonNode rainSums = daily != null ? daily.get("precipitation_sum") : null;
        if (rainSums != null && rainSums.isArray()) {
            for (int i = 0; i < Math.min(7, rainSums.size()); i++) {
                if (rainSums.get(i).isNumber()) {
                    total7dRain += rainSums.get(i).asDouble();
                }
            }
        }
        total7dRain = Math.round(total7dRain * 10.0) / 10.0;

        String riskLevel;
        String adviceEn;
        String adviceKh;
        if ((peak7d != null && peak7d >= 2000.0) || total7dRain >= 120.0) {
            riskLevel = "HIGH";
            adviceEn = "Elevated flood risk over the next 7 days. Monitor Mekong/Tonle Sap water levels and protect low-lying crops and livestock.";
            adviceKh = "ហានិភ័យទឹកជំនន់ខ្ពស់ក្នុងរយៈពេល ៧ ថ្ងៃខាងមុខ។ សូមតាមដានកម្រិតទឹកទន្លេមេគង្គ/ទន្លេសាប និងការពារដំណាំ និងសត្វពាហនៈ។";
        } else if ((peak7d != null && peak7d >= 800.0) || total7dRain >= 60.0) {
            riskLevel = "MODERATE";
            adviceEn = "Moderate runoff expected. Keep field drainage channels clear.";
            adviceKh = "អាចមានទឹកហូរកើនឡើងមធ្យម។ សូមសម្អាតប្រឡាយបង្ហូរទឹកក្នុងស្រែចម្ការ។";
        } else {
            riskLevel = "LOW";
            adviceEn = "Low flood risk for the next 7 days.";
            adviceKh = "ហានិភ័យទឹកជំនន់ទាបសម្រាប់រយៈពេល ៧ ថ្ងៃខាងមុខ។";
        }

        return new FloodRiskDto(
                loc.code(),
                loc.nameEn(),
                loc.nameKh(),
                currentDischarge,
                peak7d,
                total7dRain,
                riskLevel,
                adviceEn,
                adviceKh
        );
    }

    private Double extractMetric(CurrentWeatherDto current, String metric) {
        return switch (metric) {
            case "TEMP_C" -> current.tempC();
            case "PRECIP_MM" -> current.precipMm();
            case "UV" -> current.uv();
            case "PM25" -> current.aqi() != null ? current.aqi().pm25() : null;
            default -> null;
        };
    }
}
