package rupp.co.weather.features.alerts.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import rupp.co.weather.common.cleaning.DataCleaner;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.agriculture.dto.DryingWindowDto;
import rupp.co.weather.features.agriculture.dto.FarmingAdvisoryDto;
import rupp.co.weather.features.agriculture.dto.SprayWindowDto;
import rupp.co.weather.features.agriculture.service.AgricultureAdvisoryService;
import rupp.co.weather.features.alerts.domain.AlertRule;
import rupp.co.weather.features.alerts.domain.WeatherAlert;
import rupp.co.weather.features.alerts.dto.AlertRuleRequestDto;
import rupp.co.weather.features.alerts.dto.FloodRiskDto;
import rupp.co.weather.features.alerts.repository.AlertRuleRepository;
import rupp.co.weather.features.alerts.repository.WeatherAlertRepository;
import rupp.co.weather.features.billing.domain.SubscriptionPlan;
import rupp.co.weather.features.billing.service.BillingService;
import rupp.co.weather.features.location.dto.LocationSearchResultDto;
import rupp.co.weather.features.location.service.LocationService;
import rupp.co.weather.features.notification.domain.NotificationSubscription;
import rupp.co.weather.features.notification.repository.NotificationSubscriptionRepository;
import rupp.co.weather.features.weather.dto.CurrentWeatherDto;
import rupp.co.weather.features.weather.dto.ForecastDto;
import rupp.co.weather.features.weather.dto.MarineSafetyDto;
import rupp.co.weather.features.weather.service.WeatherService;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static rupp.co.weather.features.weather.service.ForecastQuality.*;

/**
 * Evaluates manual weather threshold rules AND automated plan-tiered alerts across every active
 * subscribed location (weather, flood, coastal sea, and PRO agriculture advisories).
 */
@Slf4j
@Service
public class AlertService {

    private static final Set<String> COASTAL_PROVINCES = Set.of("18", "07", "23", "09");

    private final AlertRuleRepository ruleRepository;
    private final WeatherAlertRepository alertRepository;
    private final LocationService locationService;
    private final WeatherService weatherService;
    private final AlertDispatch dispatch;
    private final AlertContentAnalyzer analyzer;
    private final NotificationSubscriptionRepository subscriptionRepository;
    private final BillingService billingService;
    private final AgricultureAdvisoryService agricultureService;

    @Autowired
    public AlertService(
            AlertRuleRepository ruleRepository,
            WeatherAlertRepository alertRepository,
            LocationService locationService,
            WeatherService weatherService,
            AlertDispatch dispatch,
            AlertContentAnalyzer analyzer,
            NotificationSubscriptionRepository subscriptionRepository,
            BillingService billingService,
            AgricultureAdvisoryService agricultureService
    ) {
        this.ruleRepository = ruleRepository;
        this.alertRepository = alertRepository;
        this.locationService = locationService;
        this.weatherService = weatherService;
        this.dispatch = dispatch;
        this.analyzer = analyzer;
        this.subscriptionRepository = subscriptionRepository;
        this.billingService = billingService;
        this.agricultureService = agricultureService;
    }

    /** Convenience constructor for unit tests exercising core rule & flood logic. */
    AlertService(
            AlertRuleRepository ruleRepository,
            WeatherAlertRepository alertRepository,
            LocationService locationService,
            WeatherService weatherService,
            AlertDispatch dispatch
    ) {
        this(
                ruleRepository,
                alertRepository,
                locationService,
                weatherService,
                dispatch,
                new AlertContentAnalyzer(null, new ObjectMapper()),
                null,
                null,
                null
        );
    }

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
        return alertRepository.visibleAlerts(
                userId,
                code,
                OffsetDateTime.now().minusHours(12),
                PageRequest.of(0, code == null ? 50 : 20)
        );
    }

    public List<WeatherAlert> evaluateAllRules() {
        return evaluateMetrics("TEMP_C", "PRECIP_MM", "UV", "PM25", "WIND_KPH");
    }

    public List<WeatherAlert> evaluateMetrics(String... metrics) {
        List<String> selected = List.of(metrics);
        List<AlertRule> rules = ruleRepository.findByActiveTrueOrderByIdAsc();
        List<WeatherAlert> triggered = new ArrayList<>();

        var snapshots = new HashMap<String, CurrentWeatherDto>();
        for (AlertRule rule : rules) {
            if (!selected.contains(rule.getMetric())) continue;
            try {
                CurrentWeatherDto current = snapshots.computeIfAbsent(rule.getLocationCode(), weatherService::getCurrentWeather);
                if (current.stale() || ("province".equals(current.scope())
                        && !current.locationCode().equals(current.provinceCode()))) continue;
                Double observed = extractMetric(current, rule.getMetric());
                if (observed != null && Double.isFinite(observed) && observed >= rule.getThreshold()) {
                    boolean useAi = isPaidUser(rule.getUserId());
                    var analyzed = analyzer.analyze(
                            new AlertContentAnalyzer.AlertContext(
                                    rule.getLocationCode(),
                                    current.locationNameEn(),
                                    current.locationNameKh(),
                                    rule.getMetric(),
                                    observed,
                                    rule.getThreshold(),
                                    rule.getSeverity(),
                                    null,
                                    null
                            ),
                            useAi
                    );

                    WeatherAlert alert = buildAlert(
                            rule.getId(),
                            rule.getLocationCode(),
                            rule.getMetric(),
                            observed,
                            rule.getThreshold(),
                            rule.getSeverity(),
                            analyzed
                    );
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

    /**
     * Evaluates live weather, flood, coastal wave, and (for PRO_FARM/BUSINESS) agriculture conditions
     * across EVERY active location_code in notification_subscriptions.
     */
    public List<WeatherAlert> evaluateSubscribedLocations() {
        if (subscriptionRepository == null) return List.of();
        List<NotificationSubscription> activeSubs = subscriptionRepository.findByActiveTrueOrderByCreatedAtDesc();
        if (activeSubs.isEmpty()) return List.of();

        Map<String, List<NotificationSubscription>> byLocation = new LinkedHashMap<>();
        for (NotificationSubscription sub : activeSubs) {
            if (sub.getLocationCode() != null && !sub.getLocationCode().isBlank()) {
                byLocation.computeIfAbsent(sub.getLocationCode(), k -> new ArrayList<>()).add(sub);
            }
        }

        List<WeatherAlert> triggered = new ArrayList<>();
        int localHour = ZonedDateTime.now(CAMBODIA).getHour();

        for (var entry : byLocation.entrySet()) {
            String code = entry.getKey();
            List<NotificationSubscription> subs = entry.getValue();
            boolean hasPaidSubscriber = subs.stream().anyMatch(s -> isPaidUser(s.getUserId()));

            try {
                CurrentWeatherDto current = weatherService.getCurrentWeather(code);
                if (current == null || current.stale()) continue;

                // Optional live farm telemetry context for AI enrichment on paid plans
                FarmingAdvisoryDto agri = null;
                if (hasPaidSubscriber && agricultureService != null) {
                    try {
                        agri = agricultureService.getAdvisory(code, "RICE_WET");
                    } catch (Exception ex) {
                        log.debug("Agri advisory unavailable for {}: {}", code, ex.getMessage());
                    }
                }
                String extraEn = buildTelemetryEn(current, agri);
                String extraKh = buildTelemetryKh(current, agri);

                // 1. Heavy Rain / Storm (>=20mm -> In-App+TG; >=35mm -> +Email; 3h)
                if (current.precipMm() != null && current.precipMm() >= 20.0) {
                    boolean severe = current.precipMm() >= 35.0;
                    maybeDispatch(triggered, subs, code, current.locationNameEn(), current.locationNameKh(),
                            "PRECIP_MM", current.precipMm(), severe ? 35.0 : 20.0,
                            severe ? "EXTREME" : "HIGH", 3, true, severe, hasPaidSubscriber, extraEn, extraKh);
                }

                // 2. Strong Wind (>=45 km/h -> In-App+TG; >=60 km/h -> +Email; 3h)
                if (current.windKph() != null && current.windKph() >= 45.0) {
                    boolean severe = current.windKph() >= 60.0;
                    maybeDispatch(triggered, subs, code, current.locationNameEn(), current.locationNameKh(),
                            "WIND_KPH", current.windKph(), severe ? 60.0 : 45.0,
                            severe ? "EXTREME" : "HIGH", 3, true, severe, hasPaidSubscriber, extraEn, extraKh);
                }

                // 3. Extreme Heat (>=38°C -> In-App+TG; >=40°C -> +Email; 4h)
                if (current.tempC() != null && current.tempC() >= 38.0) {
                    boolean severe = current.tempC() >= 40.0;
                    maybeDispatch(triggered, subs, code, current.locationNameEn(), current.locationNameKh(),
                            "TEMP_C", current.tempC(), severe ? 40.0 : 38.0,
                            severe ? "EXTREME" : "HIGH", 4, true, severe, hasPaidSubscriber, extraEn, extraKh);
                }

                // 4. Very High UV (>=8 -> In-App; >=9 daytime 10AM-3PM -> +TG; 6h)
                if (current.uv() != null && current.uv() >= 8.0) {
                    boolean sendTg = current.uv() >= 9.0 && localHour >= 10 && localHour <= 15;
                    maybeDispatch(triggered, subs, code, current.locationNameEn(), current.locationNameKh(),
                            "UV", current.uv(), sendTg ? 9.0 : 8.0,
                            sendTg ? "HIGH" : "MODERATE", 6, sendTg, false, hasPaidSubscriber, extraEn, extraKh);
                }

                // 5. Poor Air / PM2.5 (>=55.5 -> In-App+TG; >=150.5 -> +Email; 6h)
                Double pm25 = current.aqi() != null ? current.aqi().pm25() : null;
                if (pm25 != null && pm25 >= 55.5) {
                    boolean severe = pm25 >= 150.5;
                    maybeDispatch(triggered, subs, code, current.locationNameEn(), current.locationNameKh(),
                            "PM25", pm25, severe ? 150.5 : 55.5,
                            severe ? "EXTREME" : "HIGH", 6, true, severe, hasPaidSubscriber, extraEn, extraKh);
                }

                // 6. Flood Risk (GloFAS High/Extreme -> In-App+TG+Email; 6h)
                FloodRiskDto flood = getFloodRisk(code);
                if ("HIGH".equalsIgnoreCase(flood.riskLevel()) || "EXTREME".equalsIgnoreCase(flood.riskLevel())) {
                    double indicator = flood.peak7DayDischargeM3s() != null ? flood.peak7DayDischargeM3s() : 2000.0;
                    maybeDispatch(triggered, subs, code, current.locationNameEn(), current.locationNameKh(),
                            "FLOOD", indicator, 2000.0,
                            "EXTREME", 6, true, true, hasPaidSubscriber, extraEn, extraKh);
                }

                // 7. Coastal Rough Sea (Preah Sihanouk 18, Kampot 07, Kep 23, Koh Kong 09)
                String provinceCode = code.length() >= 2 ? code.substring(0, 2) : code;
                if (COASTAL_PROVINCES.contains(provinceCode)) {
                    try {
                        MarineSafetyDto marine = weatherService.getMarineSafety(code);
                        Double wave = marine.maxWaveHeight24hM() != null ? marine.maxWaveHeight24hM() : marine.currentWaveHeightM();
                        if (wave != null && wave >= 1.5) {
                            boolean severe = wave >= 2.0;
                            maybeDispatch(triggered, subs, code, current.locationNameEn(), current.locationNameKh(),
                                    "COASTAL_WAVE", wave, severe ? 2.0 : 1.5,
                                    severe ? "EXTREME" : "HIGH", 6, true, severe, hasPaidSubscriber, extraEn, extraKh);
                        }
                    } catch (Exception ex) {
                        log.debug("Marine forecast unavailable for coastal code {}: {}", code, ex.getMessage());
                    }
                }

                // 8. Agriculture Alerts (PRO_FARM / BUSINESS subscribers only)
                if (hasPaidSubscriber && agri != null) {
                    List<NotificationSubscription> paidSubs = subs.stream()
                            .filter(s -> isPaidUser(s.getUserId()))
                            .toList();

                    // 8a. Soil Dryness / IRRIGATE (12h cooldown)
                    if (agri.irrigation() != null && "IRRIGATE".equalsIgnoreCase(agri.irrigation().action())) {
                        double et0 = agri.irrigation().todayEt0Mm() != null ? agri.irrigation().todayEt0Mm() : 4.5;
                        maybeDispatch(triggered, paidSubs, code, current.locationNameEn(), current.locationNameKh(),
                                "AGRI_IRRIGATE", et0, 4.0, "MODERATE", 12, true, true, true, extraEn, extraKh);
                    }

                    // 8b. Do-Not-Spray warning (6h cooldown)
                    if (agri.bestSprayWindows() != null && !agri.bestSprayWindows().isEmpty()) {
                        SprayWindowDto first = agri.bestSprayWindows().getFirst();
                        if ("AVOID".equalsIgnoreCase(first.rating()) || "POOR".equalsIgnoreCase(first.rating())) {
                            double val = Math.max(first.avgWindKph(), first.maxRainProbPct());
                            maybeDispatch(triggered, paidSubs, code, current.locationNameEn(), current.locationNameKh(),
                                    "AGRI_SPRAY", val, 50.0, "MODERATE", 6, true, false, true, extraEn, extraKh);
                        }
                    }

                    // 8c. Sun-Drying risk (12h cooldown)
                    if (agri.dryingWindows() != null && !agri.dryingWindows().isEmpty()) {
                        DryingWindowDto todayDry = agri.dryingWindows().getFirst();
                        if ("AVOID".equalsIgnoreCase(todayDry.rating()) || "POOR".equalsIgnoreCase(todayDry.rating())) {
                            maybeDispatch(triggered, paidSubs, code, current.locationNameEn(), current.locationNameKh(),
                                    "AGRI_DRYING", todayDry.maxRainProbPct(), 40.0, "MODERATE", 12, true, false, true, extraEn, extraKh);
                        }
                    }
                }
            } catch (Exception ex) {
                log.warn("Failed evaluating subscribed location {}: {}", code, ex.getMessage());
            }
        }
        return triggered;
    }

    /**
     * Sends the optional 6:30 AM (Asia/Phnom_Penh) Daily Morning Briefing to PRO_FARM / BUSINESS subscribers.
     */
    public int sendDailyMorningBriefings() {
        if (subscriptionRepository == null) return 0;
        List<NotificationSubscription> paidSubs = subscriptionRepository.findByActiveTrueOrderByCreatedAtDesc()
                .stream()
                .filter(s -> isPaidUser(s.getUserId()))
                .toList();
        if (paidSubs.isEmpty()) return 0;

        Map<String, List<NotificationSubscription>> byLocation = new LinkedHashMap<>();
        for (NotificationSubscription sub : paidSubs) {
            byLocation.computeIfAbsent(sub.getLocationCode(), k -> new ArrayList<>()).add(sub);
        }

        int sent = 0;
        for (var entry : byLocation.entrySet()) {
            String code = entry.getKey();
            List<NotificationSubscription> subs = entry.getValue();
            try {
                CurrentWeatherDto current = weatherService.getCurrentWeather(code);
                if (current == null || current.stale()) continue;
                FarmingAdvisoryDto agri = null;
                if (agricultureService != null) {
                    try {
                        agri = agricultureService.getAdvisory(code, "RICE_WET");
                    } catch (Exception ignored) { /* optional */ }
                }
                double temp = current.tempC() != null ? current.tempC() : 28.0;
                List<WeatherAlert> out = new ArrayList<>();
                maybeDispatch(out, subs, code, current.locationNameEn(), current.locationNameKh(),
                        "MORNING_BRIEFING", temp, 0.0, "MODERATE", 24, true, true, true,
                        buildTelemetryEn(current, agri), buildTelemetryKh(current, agri));
                if (!out.isEmpty()) sent++;
            } catch (Exception ex) {
                log.warn("Morning briefing skipped for {}: {}", code, ex.getMessage());
            }
        }
        return sent;
    }

    private void maybeDispatch(
            List<WeatherAlert> triggered,
            List<NotificationSubscription> subs,
            String locationCode,
            String locNameEn,
            String locNameKh,
            String metric,
            double observed,
            double threshold,
            String severity,
            int cooldownHours,
            boolean sendTelegram,
            boolean sendEmail,
            boolean useAi,
            String extraEn,
            String extraKh
    ) {
        List<Long> targetSubIds = subs.stream()
                .filter(s -> (sendTelegram && "TELEGRAM".equalsIgnoreCase(s.getChannel()))
                        || (sendEmail && "EMAIL".equalsIgnoreCase(s.getChannel())))
                .map(NotificationSubscription::getId)
                .toList();

        var analyzed = analyzer.analyze(
                new AlertContentAnalyzer.AlertContext(
                        locationCode, locNameEn, locNameKh, metric, observed, threshold, severity, extraEn, extraKh
                ),
                useAi
        );

        WeatherAlert alert = buildAlert(null, locationCode, metric, observed, threshold, severity, analyzed);
        String channelKey = (sendTelegram ? "T" : "") + (sendEmail ? "E" : "I");
        if (dispatch.recordSubscriptionAlert(alert, targetSubIds, cooldownHours, channelKey)) {
            triggered.add(alert);
        }
    }

    private WeatherAlert buildAlert(
            Long ruleId,
            String locationCode,
            String metric,
            double observed,
            double threshold,
            String severity,
            AlertContentAnalyzer.AnalyzedAlert analyzed
    ) {
        return WeatherAlert.builder()
                .ruleId(ruleId)
                .locationCode(locationCode)
                .metric(metric)
                .observedValue(observed)
                .threshold(threshold)
                .severity(severity)
                .messageEn(analyzed.summaryEn())
                .messageKh(analyzed.summaryKh())
                .happeningEn(analyzed.happeningEn())
                .happeningKh(analyzed.happeningKh())
                .impactEn(analyzed.impactEn())
                .impactKh(analyzed.impactKh())
                .solutionEn(analyzed.solutionEn())
                .solutionKh(analyzed.solutionKh())
                .aiAnalyzed(analyzed.aiAnalyzed())
                .triggeredAt(OffsetDateTime.now())
                .active(true)
                .build();
    }

    boolean isPaidUser(Long userId) {
        if (userId == null || billingService == null) return false;
        try {
            SubscriptionPlan plan = billingService.getEffectivePlan(userId);
            return plan != null && !"FREE".equalsIgnoreCase(plan.getCode());
        } catch (Exception ex) {
            return false;
        }
    }

    private String buildTelemetryEn(CurrentWeatherDto c, FarmingAdvisoryDto agri) {
        StringBuilder sb = new StringBuilder();
        if (c.tempC() != null) sb.append(String.format("Temp %.1f°C", c.tempC()));
        if (c.humidity() != null) sb.append(String.format(", Humidity %d%%", c.humidity()));
        if (c.windKph() != null) sb.append(String.format(", Wind %.1f km/h", c.windKph()));
        if (agri != null && agri.irrigation() != null) {
            sb.append(", Irrigation=").append(agri.irrigation().action());
            if (agri.currentVpdKpa() != null) sb.append(String.format(", VPD=%.2f kPa", agri.currentVpdKpa()));
        }
        return sb.toString();
    }

    private String buildTelemetryKh(CurrentWeatherDto c, FarmingAdvisoryDto agri) {
        StringBuilder sb = new StringBuilder();
        if (c.tempC() != null) sb.append(String.format("សីតុណ្ហភាព %.1f°C", c.tempC()));
        if (c.humidity() != null) sb.append(String.format(" សំណើម %d%%", c.humidity()));
        if (c.windKph() != null) sb.append(String.format(" ខ្យល់ %.1f គ.ម/ម៉", c.windKph()));
        if (agri != null && agri.irrigation() != null) {
            sb.append(" ការស្រោចស្រព=").append(agri.irrigation().action());
        }
        return sb.toString();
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
                "ទិន្នន័យបច្ចុប្បន្នមិនគ្រប់គ្រាន់សម្រាប់ការប៉ាន់ស្មាន ៧ ថ្ងៃទេ។ សូមតាមដានការព្រមានផ្លូវការ។");
    }

    private Double extractMetric(CurrentWeatherDto current, String metric) {
        return switch (metric) {
            case "TEMP_C" -> current.tempC();
            case "PRECIP_MM" -> current.precipMm();
            case "UV" -> current.uv();
            case "PM25" -> current.aqi() != null ? current.aqi().pm25() : null;
            case "WIND_KPH" -> current.windKph();
            default -> null;
        };
    }
}
