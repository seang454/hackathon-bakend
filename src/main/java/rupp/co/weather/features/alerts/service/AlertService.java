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
import org.springframework.data.domain.PageRequest;
import rupp.co.weather.features.weather.dto.CurrentWeatherDto;
import rupp.co.weather.features.weather.dto.ForecastDto;
import rupp.co.weather.features.weather.service.WeatherService;
import tools.jackson.databind.JsonNode;

import java.time.OffsetDateTime;

import static rupp.co.weather.features.weather.service.ForecastQuality.*;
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
    private final AlertDispatch dispatch;

    public AlertRule createRule(Long userId, AlertRuleRequestDto req) {
        String code = DataCleaner.normalizeAdminCode(req.locationCode());
        if (code == null) {
            throw ApiException.badRequest("Invalid locationCode: " + req.locationCode());
        }
        String metric = req.metric().trim().toUpperCase();
        locationService.getByCode(code);
        if (!List.of("TEMP_C", "PRECIP_MM", "UV", "PM25", "WIND_KPH").contains(metric)
                || !Double.isFinite(req.threshold())) {
            throw ApiException.badRequest("Unsupported metric or threshold");
        }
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

    public List<WeatherAlert> listActiveAlerts(String locationCode, Long userId) {
        String code = null;
        if (locationCode != null && !locationCode.isBlank()) {
            code = DataCleaner.normalizeAdminCode(locationCode);
            if (code == null) throw ApiException.badRequest("Invalid location code");
        }
        return alertRepository.visibleAlerts(userId, code, OffsetDateTime.now().minusHours(3), PageRequest.of(0, code == null ? 50 : 20));
    }

    public List<WeatherAlert> evaluateAllRules() {
        return evaluateMetrics("TEMP_C", "PRECIP_MM", "UV", "PM25", "WIND_KPH");
    }

    public List<WeatherAlert> evaluateMetrics(String... metrics) {
        List<String> selected = List.of(metrics);
        List<AlertRule> rules = ruleRepository.findByActiveTrueOrderByIdAsc();
        List<WeatherAlert> triggered = new ArrayList<>();

        var snapshots = new java.util.HashMap<String, CurrentWeatherDto>();
        for (AlertRule rule : rules) {
            if (!selected.contains(rule.getMetric())) continue;
            try {
                CurrentWeatherDto current = snapshots.computeIfAbsent(rule.getLocationCode(), weatherService::getCurrentWeather);
                if (current.stale() || ("province".equals(current.scope())
                        && !current.locationCode().equals(current.provinceCode()))) continue;
                Double observed = extractMetric(current, rule.getMetric());
                if (observed != null && Double.isFinite(observed) && observed >= rule.getThreshold()) {
                    String msgEn = String.format("[%s] %s alert in %s: %s %.1f (threshold %.1f)",
                            rule.getSeverity(), rule.getMetric(), current.locationNameEn(),
                            "model_grid".equals(current.scope()) ? "estimated" : "observed", observed, rule.getThreshold());
                    String msgKh = String.format("[%s] ការព្រមាន %s នៅ %s៖ %s %.1f (កម្រិត %.1f)",
                            rule.getSeverity(), rule.getMetric(), current.locationNameKh(),
                            "model_grid".equals(current.scope()) ? "ប៉ាន់ស្មាន" : "វាស់បាន", observed, rule.getThreshold());

                    WeatherAlert alert = WeatherAlert.builder()
                            .ruleId(rule.getId())
                            .locationCode(rule.getLocationCode())
                            .metric(rule.getMetric())
                            .observedValue(observed)
                            .threshold(rule.getThreshold())
                            .severity(rule.getSeverity())
                            .messageEn(msgEn)
                            .messageKh(msgKh)
                            .triggeredAt(OffsetDateTime.now())
                            .active(true)
                            .build();
                    if (dispatch.record(alert)) triggered.add(alert);
                } else if (observed != null && Double.isFinite(observed)) {
                    dispatch.resolve(rule.getId());
                }
            } catch (Exception ex) {
                log.warn("Failed evaluating alert rule {}: {}", rule.getId(), ex.getMessage());
            }
        }
        return triggered;
    }

    public FloodRiskDto getFloodRisk(String code) {
        LocationSearchResultDto loc = locationService.getByCode(code);
        JsonNode river;
        ForecastDto forecast;
        try {
            river = weatherService.getFloodForecast(loc.code());
            forecast = weatherService.getForecast(loc.code());
        } catch (RuntimeException unavailable) {
            log.warn("Flood forecast unavailable for {}", loc.code());
            return unknown(loc);
        }
        if (river == null || !usable(forecast)) return unknown(loc);
        JsonNode daily = forecast.forecast().path("daily");
        JsonNode flow = river.path("daily");
        if (!dated(daily, 7) || !dated(flow, 7)) return unknown(loc);
        double peak7d = 0;
        double total7dRain = 0;
        for (int i = 0; i < 7; i++) {
            Double discharge = value(flow.get("river_discharge"), i);
            Double rain = value(daily.get("precipitation_sum"), i);
            if (discharge == null || discharge < 0 || rain == null || rain < 0) return unknown(loc);
            peak7d = Math.max(peak7d, discharge);
            total7dRain += rain;
        }
        Double currentDischarge = value(flow.get("river_discharge"), 0);
        String riskLevel;
        String adviceEn;
        String adviceKh;
        if (peak7d >= 2000.0 || total7dRain >= 120.0) {
            riskLevel = "HIGH";
            adviceEn = "Elevated flood risk over the next 7 days. Monitor Mekong/Tonle Sap water levels and protect low-lying crops and livestock.";
            adviceKh = "ហានិភ័យទឹកជំនន់ខ្ពស់ក្នុងរយៈពេល ៧ ថ្ងៃខាងមុខ។ សូមតាមដានកម្រិតទឹកទន្លេមេគង្គ/ទន្លេសាប និងការពារដំណាំ និងសត្វពាហនៈ។";
        } else if (peak7d >= 800.0 || total7dRain >= 60.0) {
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
                Math.round(total7dRain * 10.0) / 10.0,
                riskLevel,
                "Preliminary estimate. " + adviceEn,
                "ការប៉ាន់ស្មានបឋម។ " + adviceKh
        );
    }

    private FloodRiskDto unknown(LocationSearchResultDto loc) {
        return new FloodRiskDto(loc.code(), loc.nameEn(), loc.nameKh(), null, null, null, "UNKNOWN",
                "Insufficient current data for a seven-day estimate. Check official warnings.",
                "ទិន្នន័យមិនគ្រប់គ្រាន់។ សូមពិនិត្យការព្រមានផ្លូវការ។");
    }

    private Double extractMetric(CurrentWeatherDto current, String metric) {
        return switch (metric) {
            case "TEMP_C" -> current.tempC();
            case "PRECIP_MM" -> current.precipMm();
            case "WIND_KPH" -> current.windKph();
            case "UV" -> current.uv();
            case "PM25" -> current.aqi() != null ? current.aqi().pm25() : null;
            default -> null;
        };
    }
}
