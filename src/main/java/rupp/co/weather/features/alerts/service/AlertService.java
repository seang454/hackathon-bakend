package rupp.co.weather.features.alerts.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import rupp.co.weather.common.cleaning.DataCleaner;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.agriculture.domain.CropProfile;
import rupp.co.weather.features.alerts.domain.AlertRule;
import rupp.co.weather.features.alerts.domain.WeatherAlert;
import rupp.co.weather.features.alerts.dto.AlertRuleRequestDto;
import rupp.co.weather.features.alerts.dto.FloodRiskDto;
import rupp.co.weather.features.alerts.repository.AlertRuleRepository;
import rupp.co.weather.features.alerts.repository.WeatherAlertRepository;
import rupp.co.weather.features.alerts.safety.*;
import rupp.co.weather.features.alerts.safety.AlertLifecycleService.IncidentKey;
import rupp.co.weather.features.alerts.safety.AlertLifecycleService.Outcome;
import rupp.co.weather.features.alerts.safety.AlertLocationResolver.LocationLabel;
import rupp.co.weather.features.alerts.safety.AlertMessageRenderer.CropName;
import rupp.co.weather.features.alerts.safety.AlertSeverityPolicy.Decision;
import rupp.co.weather.features.auth.domain.FavoriteLocation;
import rupp.co.weather.features.auth.repository.FavoriteLocationRepository;
import rupp.co.weather.features.location.dto.LocationSearchResultDto;
import rupp.co.weather.features.location.service.LocationService;
import rupp.co.weather.features.notification.domain.NotificationSubscription;
import rupp.co.weather.features.notification.repository.NotificationSubscriptionRepository;
import rupp.co.weather.features.weather.service.WeatherService;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static rupp.co.weather.features.weather.service.ForecastQuality.CAMBODIA;

/**
 * Decides which conditions to evaluate for whom. Evidence, severity, wording, state and delivery each belong to
 * their own component in the safety package; nothing here formats a value or picks a severity.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AlertService {

    /** What a user may set a personal reminder on. WIND_KPH stays sustained wind; GUST_KPH is the peak gust. */
    private static final List<String> RULE_METRICS = List.of("TEMP_C", "PRECIP_MM", "UV", "PM25", "WIND_KPH", "GUST_KPH");
    private static final Set<String> RULE_SEVERITIES = Set.of("LOW", "MEDIUM", "HIGH", "CRITICAL");
    private static final List<String> PUBLIC_CURRENT = List.of("PRECIP_MM", "GUST_KPH", "TEMP_C", "UV", "PM25");
    private static final Set<String> COASTAL_PROVINCES = Set.of("18", "07", "23", "09");
    private static final Set<String> PAID_TYPES = Set.of(AlertType.PERSONAL_ADVISORY.name(), AlertType.BRIEFING.name());

    private final AlertRuleRepository ruleRepository;
    private final WeatherAlertRepository alertRepository;
    private final LocationService locationService;
    private final WeatherService weatherService;
    private final NotificationSubscriptionRepository subscriptionRepository;
    private final FavoriteLocationRepository favoriteRepository;
    private final FloodBaselineRepository floodBaselines;
    private final AlertSafetyProperties properties;
    private final AlertLocationResolver locations;
    private final WeatherEvidenceCollector collector;
    private final AlertSeverityPolicy severityPolicy;
    private final FloodRiskEvaluator floodEvaluator;
    private final AgricultureAlertEvaluator agriculture;
    private final AlertDeliveryPolicy delivery;
    private final AlertLifecycleService lifecycle;
    private final AlertContentAnalyzer analyzer;
    private final ObjectMapper json;

    // ------------------------------------------------------------------ rules and reads

    public AlertRule createRule(Long userId, AlertRuleRequestDto req) {
        String code = DataCleaner.normalizeAdminCode(req.locationCode());
        if (code == null) {
            throw ApiException.badRequest("Invalid locationCode: " + req.locationCode());
        }
        String metric = req.metric().trim().toUpperCase(Locale.ROOT);
        locationService.getByCode(code);
        if (!RULE_METRICS.contains(metric) || !AlertEvidenceValidator.possible(metric, req.threshold())) {
            throw ApiException.badRequest("Unsupported metric or threshold");
        }
        String severity = (req.severity() == null || req.severity().isBlank())
                ? "HIGH" : req.severity().trim().toUpperCase(Locale.ROOT);
        if (!RULE_SEVERITIES.contains(severity)) throw ApiException.badRequest("Unsupported severity");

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
        lifecycle.withdrawRule(id);
    }

    /** Only alerts whose evidence is still valid, and paid advice only while the plan is in force. */
    public List<WeatherAlert> listActiveAlerts(String locationCode, Long userId) {
        String code = null;
        if (locationCode != null && !locationCode.isBlank()) {
            code = DataCleaner.normalizeAdminCode(locationCode);
            if (code == null) throw ApiException.badRequest("Invalid location code");
        }
        List<WeatherAlert> visible = alertRepository.visibleAlerts(userId, code, OffsetDateTime.now(),
                PageRequest.of(0, code == null ? 50 : 20)).stream()
                .filter(a -> properties.metricEnabled(a.getMetric())).toList();
        if (visible.stream().noneMatch(a -> PAID_TYPES.contains(a.getAlertType())) || delivery.entitled(userId)) return visible;
        return visible.stream().filter(a -> !PAID_TYPES.contains(a.getAlertType())).toList();
    }

    // ------------------------------------------------------------------ evaluation

    public List<WeatherAlert> evaluateAllRules() {
        return evaluateMetrics(RULE_METRICS.toArray(String[]::new));
    }

    /**
     * Personal reminders. A rule without an owner has nobody to remind and is skipped: public hazards are covered
     * by {@link #evaluateSubscribedLocations()}, so evaluating both would send the same event twice.
     */
    public List<WeatherAlert> evaluateMetrics(String... metrics) {
        if (evaluationOff()) return List.of();
        List<String> selected = List.of(metrics);
        List<WeatherAlert> raised = new ArrayList<>();
        Map<String, Optional<LocationLabel>> places = new HashMap<>();
        Map<String, WeatherEvidenceCollector.Result> evidence = new HashMap<>();
        for (AlertRule rule : ruleRepository.findByActiveTrueOrderByIdAsc()) {
            if (rule.getUserId() == null || !selected.contains(rule.getMetric())) continue;
            try {
                evaluateRule(rule, places, evidence).ifPresent(raised::add);
            } catch (RuntimeException ex) {
                log.warn("alert_evaluation_failed rule={} error={}", rule.getId(), ex.getClass().getSimpleName());
            }
        }
        return raised;
    }

    private Optional<WeatherAlert> evaluateRule(AlertRule rule, Map<String, Optional<LocationLabel>> places,
                                                Map<String, WeatherEvidenceCollector.Result> cache) {
        String code = rule.getLocationCode();
        String metric = rule.getMetric();
        var target = new Target(AlertType.PERSONAL_REMINDER, rule.getUserId(), null, rule.getId(), Duration.ofHours(3));
        LocationLabel place = places.computeIfAbsent(code, locations::resolve).orElse(null);
        if (place == null) {
            return apply(HazardSignal.unknown(metric, AlertSuppressionReason.INVALID_LOCATION), code, target, List.of());
        }
        if (!properties.metricEnabled(metric)) {
            return apply(HazardSignal.unknown(metric, AlertSuppressionReason.METRIC_DISABLED), code, target, List.of());
        }
        var found = cache.computeIfAbsent(code + ":" + metric, k -> collector.current(place, metric));
        HazardSignal signal;
        if (found.evidence() == null) {
            signal = HazardSignal.unknown(metric, found.reason());
        } else if (found.evidence().primary().value() >= rule.getThreshold()) {
            // The person chose this limit, so it is always a reminder and never carries a hazard severity.
            signal = HazardSignal.triggered(found.evidence().toBuilder().severity(AlertSeverity.ADVISORY).build(), rule.getThreshold());
        } else {
            signal = HazardSignal.clear(found.evidence());
        }
        List<NotificationSubscription> own = subscriptionRepository.findByUserIdAndActiveTrueOrderByCreatedAtDesc(rule.getUserId())
                .stream().filter(s -> code.equals(s.getLocationCode()) && !coveredByPublicAlert(signal, s)).toList();
        return apply(signal, code, target, own);
    }

    /** The same reading already reaches this subscription as a public hazard, so do not send it twice. */
    private boolean coveredByPublicAlert(HazardSignal signal, NotificationSubscription sub) {
        if (signal.state() != HazardSignal.State.TRIGGERED || !PUBLIC_CURRENT.contains(signal.metric())) return false;
        var c = severityPolicy.classify(signal.evidence().primary());
        return c.decision() == Decision.TRIGGERED && delivery.route(AlertType.PUBLIC_HAZARD,
                signal.evidence().toBuilder().severity(c.severity()).build(), sub.getChannel(), OffsetDateTime.now()).isEmpty();
    }

    /** Public hazards once per subscribed location, then crop advice separately for each paying farmer. */
    public List<WeatherAlert> evaluateSubscribedLocations() {
        lifecycle.expire();
        if (evaluationOff()) return List.of();
        List<WeatherAlert> raised = new ArrayList<>();
        subscriptionsByLocation().forEach((code, subs) -> {
            LocationLabel place = locations.resolve(code).orElse(null);
            if (place == null) {
                suppressed(code, "ALL", AlertType.PUBLIC_HAZARD, AlertSuppressionReason.INVALID_LOCATION);
                return;
            }
            for (String metric : PUBLIC_CURRENT) {
                guarded(raised, code, metric, publicTarget(metric), subs, () -> currentHazard(place, metric));
            }
            guarded(raised, code, "FLOOD", publicTarget("FLOOD"), subs, () -> floodHazard(place));
            if (COASTAL_PROVINCES.contains(place.provinceCode())) {
                guarded(raised, code, "COASTAL_WAVE", publicTarget("COASTAL_WAVE"), subs, () -> classify("COASTAL_WAVE", collector.coastalWave(place)));
            }
            farmers(code, subs).forEach((userId, own) -> {
                List<CropProfile> crops = savedCrops(userId, code);
                if (crops.isEmpty()) suppressed(code, "AGRICULTURE", AlertType.PERSONAL_ADVISORY, AlertSuppressionReason.MISSING_CROP);
                for (CropProfile crop : crops) {
                    guarded(raised, code, "AGRI_IRRIGATE", cropTarget(userId, crop, 12), own, () -> agriculture.irrigation(place, crop));
                    guarded(raised, code, "AGRI_SPRAY", cropTarget(userId, crop, 6), own, () -> agriculture.spraying(place, crop));
                    guarded(raised, code, "AGRI_DRYING", cropTarget(userId, crop, 12), own, () -> agriculture.drying(place, crop));
                }
            });
        });
        return raised;
    }

    /** One complete briefing per paying farmer and location at 06:30 Cambodia time, or none. */
    public int sendDailyMorningBriefings() {
        if (evaluationOff()) return 0;
        List<WeatherAlert> raised = new ArrayList<>();
        subscriptionsByLocation().forEach((code, subs) -> farmers(code, subs).forEach((userId, own) -> {
            LocationLabel place = locations.resolve(code).orElse(null);
            List<CropProfile> crops = savedCrops(userId, code);
            if (place == null || crops.isEmpty()) {
                suppressed(code, "MORNING_BRIEFING", AlertType.BRIEFING,
                        place == null ? AlertSuppressionReason.INVALID_LOCATION : AlertSuppressionReason.MISSING_CROP);
                return;
            }
            CropProfile crop = crops.getFirst();
            guarded(raised, code, "MORNING_BRIEFING", new Target(AlertType.BRIEFING, userId, crop, null, Duration.ofHours(20)),
                    own, () -> agriculture.briefing(place));
        }));
        return raised.size();
    }

    private HazardSignal currentHazard(LocationLabel place, String metric) {
        return classify(metric, collector.current(place, metric));
    }

    private HazardSignal classify(String metric, WeatherEvidenceCollector.Result found) {
        if (found.evidence() == null) return HazardSignal.unknown(metric, found.reason());
        var c = severityPolicy.classify(found.evidence().primary());
        return switch (c.decision()) {
            case TRIGGERED -> HazardSignal.triggered(found.evidence().toBuilder().severity(c.severity()).build(), c.threshold());
            case BELOW_THRESHOLD -> HazardSignal.clear(found.evidence());
            case UNSUPPORTED -> HazardSignal.unknown(metric, AlertSuppressionReason.UNSUPPORTED_CLASSIFICATION);
        };
    }

    private HazardSignal floodHazard(LocationLabel place) {
        if (collector.circuitOpen(WeatherEvidenceCollector.FLOOD_API)) {
            return HazardSignal.unknown("FLOOD", AlertSuppressionReason.CIRCUIT_OPEN);
        }
        FloodRiskEvaluator.Assessment a;
        try {
            a = assessFlood(place);
        } catch (RuntimeException unavailable) {
            return HazardSignal.unknown("FLOOD", collector.unavailable(WeatherEvidenceCollector.FLOOD_API));
        }
        return switch (a.level()) {
            case UNKNOWN -> HazardSignal.unknown("FLOOD", a.reason());
            case LOW -> HazardSignal.clear(a.evidence());
            case MODERATE, HIGH -> HazardSignal.triggered(a.evidence(), a.threshold());
        };
    }

    // ------------------------------------------------------------------ applying a result

    /** Who an incident belongs to and how long the same severity stays quiet. */
    private record Target(AlertType type, Long userId, CropProfile crop, Long ruleId, Duration cooldown) {
        IncidentKey key(String code, String metric) {
            return new IncidentKey(code, metric, userId == null ? 0 : userId, crop == null ? "" : crop.getCode(), ruleId == null ? 0 : ruleId);
        }
    }

    private static Target publicTarget(String metric) {
        int hours = switch (metric) {
            case "PRECIP_MM", "GUST_KPH" -> 3;
            case "TEMP_C" -> 4;
            default -> 6;
        };
        return new Target(AlertType.PUBLIC_HAZARD, null, null, null, Duration.ofHours(hours));
    }

    private static Target cropTarget(Long userId, CropProfile crop, int hours) {
        return new Target(AlertType.PERSONAL_ADVISORY, userId, crop, null, Duration.ofHours(hours));
    }

    /** One failing source must not stop the other checks for this or any other location. */
    private void guarded(List<WeatherAlert> raised, String code, String metric, Target target,
                         List<NotificationSubscription> subs, java.util.function.Supplier<HazardSignal> evaluate) {
        try {
            HazardSignal signal = properties.metricEnabled(metric) ? evaluate.get()
                    : HazardSignal.unknown(metric, AlertSuppressionReason.METRIC_DISABLED);
            apply(signal, code, target, subs).ifPresent(raised::add);
        } catch (RuntimeException ex) {
            log.warn("alert_evaluation_failed location={} metric={} error={}", code, metric, ex.getClass().getSimpleName());
        }
    }

    private Optional<WeatherAlert> apply(HazardSignal signal, String code, Target target, List<NotificationSubscription> subs) {
        IncidentKey key = target.key(code, signal.metric());
        if (signal.state() == HazardSignal.State.UNKNOWN) {
            suppressed(code, signal.metric(), target.type(), signal.reason());
            lifecycle.markUnverified(key, signal.reason());
            return Optional.empty();
        }
        AlertEvidence evidence = signal.evidence();
        if (signal.state() == HazardSignal.State.CLEAR) {
            lifecycle.clear(key, evidence.referenceTime());
            return Optional.empty();
        }

        List<Long> recipients = new ArrayList<>();
        for (NotificationSubscription sub : subs) {
            var refused = delivery.route(target.type(), evidence, sub.getChannel(), OffsetDateTime.now());
            if (refused.isEmpty()) recipients.add(sub.getId());
            else log.info("alert_not_routed subscription={} channel={} location={} metric={} severity={} reason={}",
                    sub.getId(), sub.getChannel(), code, signal.metric(), evidence.severity(), refused.get());
        }
        boolean aiWorthwhile = target.type() == AlertType.PERSONAL_ADVISORY && properties.isAiContentEnabled()
                && lifecycle.wouldNotify(key, evidence.severity(), recipients, target.cooldown());
        CropName crop = target.crop() == null ? null : new CropName(target.crop().getNameEn(), target.crop().getNameKh());
        var text = analyzer.analyze(evidence, target.type(), signal.threshold(), crop, aiWorthwhile);
        WeatherAlert alert = build(signal, target, text);
        alert.setExplain(analyzer.canExplain(target.type(), signal.metric()));
        Outcome outcome = lifecycle.raise(alert, recipients, target.cooldown(), evidence.referenceTime());
        log.info("alert_evaluated location={} metric={} type={} severity={} outcome={} recipients={}",
                code, signal.metric(), target.type(), evidence.severity(), outcome, outcome == Outcome.NOTIFIED ? recipients.size() : 0);
        return outcome == Outcome.NOTIFIED || outcome == Outcome.RECORDED ? Optional.of(alert) : Optional.empty();
    }

    private WeatherAlert build(HazardSignal signal, Target target, AlertContentAnalyzer.AnalyzedAlert text) {
        AlertEvidence e = signal.evidence();
        var c = text.content();
        return WeatherAlert.builder()
                .ruleId(target.ruleId()).userId(target.userId()).cropCode(target.crop() == null ? null : target.crop().getCode())
                .alertType(target.type().name()).locationCode(e.locationCode())
                .locationNameEn(e.locationNameEn()).locationNameKh(e.locationNameKh())
                .metric(e.metric()).observedValue(e.primary().value()).unit(e.primary().unit())
                .periodMinutes(e.primary().periodMinutes()).threshold(signal.threshold()).severity(e.severity().name())
                .messageEn(c.happeningEn()).messageKh(c.happeningKh()).happeningEn(c.happeningEn()).happeningKh(c.happeningKh())
                .impactEn(c.impactEn()).impactKh(c.impactKh()).solutionEn(c.solutionEn()).solutionKh(c.solutionKh())
                .aiAnalyzed(text.aiAnalyzed())
                .provider(e.provider()).evidenceKind(e.kind().name()).evidenceScope(e.scope().name())
                .observedAt(e.observedAt()).issuedAt(e.issuedAt()).validFrom(e.validFrom()).validTo(e.validTo())
                .retrievedAt(e.retrievedAt()).expiresAt(e.expiresAt())
                .verification(e.verification().name()).corroboration(e.corroboration().name()).ruleVersion(e.ruleVersion())
                .evidenceJson(json.writeValueAsString(e))
                .triggeredAt(OffsetDateTime.now()).active(true)
                .build();
    }

    // ------------------------------------------------------------------ recipients

    private Map<String, List<NotificationSubscription>> subscriptionsByLocation() {
        Map<String, List<NotificationSubscription>> byLocation = new LinkedHashMap<>();
        for (NotificationSubscription sub : subscriptionRepository.findByActiveTrueOrderByCreatedAtDesc()) {
            if (sub.getLocationCode() != null && !sub.getLocationCode().isBlank()) {
                byLocation.computeIfAbsent(sub.getLocationCode(), k -> new ArrayList<>()).add(sub);
            }
        }
        return byLocation;
    }

    /** Paying subscribers of a location, each with only their own channels. */
    private Map<Long, List<NotificationSubscription>> farmers(String code, List<NotificationSubscription> subs) {
        Map<Long, List<NotificationSubscription>> byUser = new LinkedHashMap<>();
        for (NotificationSubscription sub : subs) {
            if (sub.getUserId() != null) byUser.computeIfAbsent(sub.getUserId(), k -> new ArrayList<>()).add(sub);
        }
        byUser.keySet().removeIf(userId -> !delivery.entitled(userId));
        return byUser;
    }

    private List<CropProfile> savedCrops(Long userId, String code) {
        return favoriteRepository.findByUserIdOrderByCreatedAtDesc(userId).stream()
                .filter(f -> code.equals(f.getLocationCode()))
                .map(FavoriteLocation::getCropCode).filter(Objects::nonNull)
                .map(c -> c.trim().toUpperCase(Locale.ROOT)).distinct()
                .map(agriculture::crop).flatMap(Optional::stream).toList();
    }

    private boolean evaluationOff() {
        if (properties.isEvaluationEnabled()) return false;
        log.warn("alert_suppressed location=ALL metric=ALL type=ALL reason={}", AlertSuppressionReason.EVALUATION_DISABLED);
        return true;
    }

    private static void suppressed(String code, String metric, AlertType type, AlertSuppressionReason reason) {
        log.info("alert_suppressed location={} metric={} type={} reason={}", code, metric, type, reason);
    }

    // ------------------------------------------------------------------ flood estimate

    private FloodRiskEvaluator.Assessment assessFlood(LocationLabel place) {
        int month = LocalDate.now(CAMBODIA).getMonthValue();
        FloodBaseline baseline = floodBaselines.findByLocationCodeAndCalendarMonthAndValidatedAtIsNotNull(place.code(), month).orElse(null);
        return floodEvaluator.evaluate(place, weatherService.getFloodForecast(place.code()), weatherService.getForecast(place.code()), baseline);
    }

    public FloodRiskDto getFloodRisk(String code) {
        LocationSearchResultDto loc = locationService.getByCode(code);
        FloodRiskEvaluator.Assessment a = null;
        try {
            LocationLabel place = locations.resolve(loc.code()).orElse(null);
            if (place != null) a = assessFlood(place);
        } catch (RuntimeException unavailable) {
            log.warn("flood_estimate_unavailable location={} error={}", loc.code(), unavailable.getClass().getSimpleName());
        }
        String level = a == null ? "UNKNOWN" : a.level().name();
        String en = switch (level) {
            case "HIGH" -> "The river model forecasts unusually high flow for this season, and rain in the area supports it. Follow official river levels.";
            case "MODERATE" -> "The river model forecasts high flow for this season, and rain in the area supports it. Keep drainage channels clear.";
            case "LOW" -> "The river model does not forecast unusually high flow for this season. This is not an official all-clear.";
            default -> "There is not enough verified river data to estimate flood risk here. This does not mean the area is safe. Check official warnings.";
        };
        String kh = switch (level) {
            case "HIGH" -> "ម៉ូដែលទន្លេព្យាករណ៍ថាលំហូរខ្ពស់ខុសធម្មតាសម្រាប់រដូវនេះ ហើយភ្លៀងក្នុងតំបន់ក៏គាំទ្រដែរ។ សូមតាមដានកម្រិតទឹកទន្លេផ្លូវការ។";
            case "MODERATE" -> "ម៉ូដែលទន្លេព្យាករណ៍ថាលំហូរខ្ពស់សម្រាប់រដូវនេះ ហើយភ្លៀងក្នុងតំបន់ក៏គាំទ្រដែរ។ សូមសម្អាតប្រឡាយបង្ហូរទឹក។";
            case "LOW" -> "ម៉ូដែលទន្លេមិនព្យាករណ៍ថាមានលំហូរខ្ពស់ខុសធម្មតាសម្រាប់រដូវនេះទេ។ នេះមិនមែនជាការបញ្ជាក់ផ្លូវការថាមានសុវត្ថិភាពទេ។";
            default -> "មិនមានទិន្នន័យទន្លេដែលបានផ្ទៀងផ្ទាត់គ្រប់គ្រាន់ដើម្បីប៉ាន់ស្មានហានិភ័យទឹកជំនន់នៅទីនេះទេ។ នេះមិនមានន័យថាតំបន់នេះមានសុវត្ថិភាពទេ។ សូមតាមដានការព្រមានផ្លូវការ។";
        };
        return new FloodRiskDto(loc.code(), loc.nameEn(), loc.nameKh(), a == null ? null : a.currentDischarge(),
                a == null ? null : a.peakDischarge(), a == null ? null : a.rain7dMm(), level,
                "Experimental estimate. " + en, "ការប៉ាន់ស្មានពិសោធន៍។ " + kh);
    }
}
