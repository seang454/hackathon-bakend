package rupp.co.weather.features.alerts.safety;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import rupp.co.weather.features.agriculture.domain.CropProfile;
import rupp.co.weather.features.agriculture.dto.DryingWindowDto;
import rupp.co.weather.features.agriculture.dto.FarmingAdvisoryDto;
import rupp.co.weather.features.agriculture.dto.IrrigationAdviceDto;
import rupp.co.weather.features.agriculture.repository.CropProfileRepository;
import rupp.co.weather.features.agriculture.service.AgricultureAdvisoryService;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Kind;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Reading;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Scope;
import rupp.co.weather.features.alerts.safety.AlertLocationResolver.LocationLabel;
import rupp.co.weather.features.weather.dto.ForecastDto;
import rupp.co.weather.features.weather.service.ForecastQuality;
import rupp.co.weather.features.weather.service.WeatherService;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static rupp.co.weather.features.alerts.safety.AlertSuppressionReason.*;
import static rupp.co.weather.features.weather.service.ForecastQuality.CAMBODIA;
import static rupp.co.weather.features.weather.service.ForecastQuality.value;

/** Crop-specific conditions for one saved plot. Every indicator keeps its own unit; nothing is combined. */
@Component
@RequiredArgsConstructor
public class AgricultureAlertEvaluator {

    static final int SPRAY_HOURS = 6;

    private final WeatherService weatherService;
    private final AgricultureAdvisoryService agricultureService;
    private final CropProfileRepository crops;
    private final WeatherEvidenceCollector collector;
    private final AlertSafetyProperties properties;

    /** A plot without a crop we know gets no crop advice. There is no default crop. */
    public Optional<CropProfile> crop(String cropCode) {
        if (cropCode == null || cropCode.isBlank()) return Optional.empty();
        return crops.findById(cropCode.trim().toUpperCase(Locale.ROOT));
    }

    public HazardSignal irrigation(LocationLabel place, CropProfile crop) {
        String metric = "AGRI_IRRIGATE";
        Source source = source(place);
        if (source.reason != null) return HazardSignal.unknown(metric, source.reason);
        IrrigationAdviceDto advice;
        try {
            FarmingAdvisoryDto advisory = agricultureService.getAdvisory(place.code(), crop.getCode());
            advice = advisory == null ? null : advisory.irrigation();
        } catch (RuntimeException unavailable) {
            return HazardSignal.unknown(metric, collector.unavailable(WeatherEvidenceCollector.FORECAST_API));
        }
        // The water standing in a rice field is not measured, so there is neither a warning nor an all-clear.
        if (advice == null || "INSUFFICIENT_DATA".equals(advice.action()) || "CHECK_WATER_LEVEL".equals(advice.action())) {
            return HazardSignal.unknown(metric, MISSING_MEASUREMENT);
        }
        String et0Unit = "mm".equals(source.dailyUnit("et0_fao_evapotranspiration")) ? "mm/day" : null;
        var found = today(place, metric, source,
                new Reading("ET0_MM_DAY", advice.todayEt0Mm(), et0Unit, 1440),
                List.of(new Reading("RAIN_DAILY_MM", advice.todayRainMm(), source.dailyUnit("precipitation_sum"), 1440),
                        new Reading("SOIL_MOISTURE", advice.rootSoilMoisture(), source.hourlyUnit("soil_moisture_3_to_9cm"), 0)));
        return signal(metric, found, "IRRIGATE".equals(advice.action()));
    }

    /**
     * Looks for conditions that are actually bad for spraying during the next six hours. This is separate from
     * the "good window" search: finding no good window can simply mean the forecast is incomplete.
     */
    public HazardSignal spraying(LocationLabel place, CropProfile crop) {
        String metric = "AGRI_SPRAY";
        Source source = source(place);
        if (source.reason != null) return HazardSignal.unknown(metric, source.reason);
        JsonNode hourly = source.root.path("hourly");
        int now = ForecastQuality.currentHour(hourly);
        if (!ForecastQuality.continuous(hourly, now, SPRAY_HOURS + 1)) return HazardSignal.unknown(metric, INCOMPLETE_SERIES);
        double wind = 0, gust = 0, probability = 0, rain = 0, temp = -100;
        int windy = 0, wet = 0, hot = 0, adverse = 0;
        for (int i = now + 1; i <= now + SPRAY_HOURS; i++) {
            Double w = value(hourly.get("wind_speed_10m"), i);
            Double g = value(hourly.get("wind_gusts_10m"), i);
            Double p = value(hourly.get("precipitation_probability"), i);
            Double r = value(hourly.get("precipitation"), i);
            Double t = value(hourly.get("temperature_2m"), i);
            if (w == null || g == null || p == null || r == null || t == null) return HazardSignal.unknown(metric, INCOMPLETE_SERIES);
            if (w < 0 || g < 0 || r < 0 || p < 0 || p > 100) return HazardSignal.unknown(metric, PHYSICALLY_INVALID);
            boolean isWindy = w > crop.getMaxSprayWindKph();
            boolean isWet = p >= properties.getSprayAdverseRainProbabilityPct() || r >= properties.getSprayAdverseRainMmPerHour();
            boolean isHot = t > crop.getMaxTempC();
            if (isWindy) windy++;
            if (isWet) wet++;
            if (isHot) hot++;
            if (isWindy || isWet || isHot) adverse++;
            wind = Math.max(wind, w);
            gust = Math.max(gust, g);
            probability = Math.max(probability, p);
            rain = Math.max(rain, r);
            temp = Math.max(temp, t);
        }
        var readings = new ArrayList<>(List.of(
                new Reading("WIND_KPH", wind, source.hourlyUnit("wind_speed_10m"), 0),
                new Reading("GUST_KPH", gust, source.hourlyUnit("wind_gusts_10m"), 60),
                new Reading("RAIN_PROBABILITY_PCT", probability, source.hourlyUnit("precipitation_probability"), 60),
                new Reading("PRECIP_MM", rain, source.hourlyUnit("precipitation"), 60),
                new Reading("TEMP_C", temp, source.hourlyUnit("temperature_2m"), 0)));
        // The stored value is the indicator that ruled out most hours, in its own unit.
        Reading primary = readings.remove(wet >= windy && wet >= hot ? 2 : windy >= hot ? 0 : 4);
        OffsetDateTime from = LocalDateTime.parse(hourly.path("time").path(now).asString()).atZone(CAMBODIA).toOffsetDateTime();
        var found = collector.validated(WeatherEvidenceCollector.Result.of(forecast(place, metric, source)
                .primary(primary).supporting(List.copyOf(readings))
                .validFrom(from).validTo(from.plusHours(SPRAY_HOURS)).build()));
        return signal(metric, found, adverse * 2 >= SPRAY_HOURS);
    }

    public HazardSignal drying(LocationLabel place, CropProfile crop) {
        String metric = "AGRI_DRYING";
        Source source = source(place);
        if (source.reason != null) return HazardSignal.unknown(metric, source.reason);
        List<DryingWindowDto> windows;
        try {
            windows = agricultureService.getDryingWindows(place.code());
        } catch (RuntimeException unavailable) {
            return HazardSignal.unknown(metric, collector.unavailable(WeatherEvidenceCollector.FORECAST_API));
        }
        // The list skips incomplete days, so its first entry may be tomorrow. Pick today by date or say nothing.
        String today = LocalDate.now(CAMBODIA).toString();
        DryingWindowDto day = windows == null ? null
                : windows.stream().filter(w -> today.equals(w.date())).findFirst().orElse(null);
        if (day == null) return HazardSignal.unknown(metric, INCOMPLETE_SERIES);
        // Drying hours end at 16:00, so advice about today is worthless after that and must expire then.
        OffsetDateTime from = LocalDate.now(CAMBODIA).atStartOfDay(CAMBODIA).toOffsetDateTime();
        var found = window(place, metric, source, from, from.plusHours(16),
                new Reading("RAIN_PROBABILITY_PCT", day.maxRainProbPct(), source.dailyUnit("precipitation_probability_max"), 1440),
                List.of(new Reading("RAIN_DAILY_MM", day.totalRainMm(), source.dailyUnit("precipitation_sum"), 1440),
                        new Reading("HUMIDITY_PCT", day.avgDaytimeHumidityPct(), source.hourlyUnit("relative_humidity_2m"), 480)));
        return signal(metric, found, "POOR".equals(day.rating()) || "AVOID".equals(day.rating()));
    }

    /** All six values or no briefing. */
    public HazardSignal briefing(LocationLabel place) {
        String metric = "MORNING_BRIEFING";
        Source source = source(place);
        if (source.reason != null) return HazardSignal.unknown(metric, source.reason);
        JsonNode hourly = source.root.path("hourly");
        JsonNode daily = source.root.path("daily");
        int now = ForecastQuality.currentHour(hourly);
        if (now < 0 || !ForecastQuality.dated(daily, 1)) return HazardSignal.unknown(metric, INCOMPLETE_SERIES);
        var found = today(place, metric, source,
                new Reading("TEMP_C", value(hourly.get("temperature_2m"), now), source.hourlyUnit("temperature_2m"), 0),
                List.of(source.daily("TEMP_MIN_C", "temperature_2m_min"), source.daily("TEMP_MAX_C", "temperature_2m_max"),
                        source.daily("RAIN_DAILY_MM", "precipitation_sum"),
                        source.daily("RAIN_PROBABILITY_PCT", "precipitation_probability_max"),
                        source.daily("GUST_KPH", "wind_gusts_10m_max")));
        if (found.evidence() == null) return HazardSignal.unknown(metric, found.reason());
        return HazardSignal.triggered(found.evidence().toBuilder().severity(AlertSeverity.INFO).build(), null);
    }

    private HazardSignal signal(String metric, WeatherEvidenceCollector.Result found, boolean adverse) {
        if (found.evidence() == null) return HazardSignal.unknown(metric, found.reason());
        AlertEvidence e = found.evidence();
        return adverse ? HazardSignal.triggered(e.toBuilder().severity(AlertSeverity.ADVISORY).build(), null) : HazardSignal.clear(e);
    }

    private WeatherEvidenceCollector.Result today(LocationLabel place, String metric, Source source, Reading primary, List<Reading> rest) {
        OffsetDateTime from = LocalDate.now(CAMBODIA).atStartOfDay(CAMBODIA).toOffsetDateTime();
        return window(place, metric, source, from, from.plusDays(1), primary, rest);
    }

    private WeatherEvidenceCollector.Result window(LocationLabel place, String metric, Source source, OffsetDateTime from,
                                                   OffsetDateTime to, Reading primary, List<Reading> rest) {
        return collector.validated(WeatherEvidenceCollector.Result.of(forecast(place, metric, source)
                .primary(primary).supporting(rest).validFrom(from).validTo(to).build()));
    }

    private static AlertEvidence.AlertEvidenceBuilder forecast(LocationLabel place, String metric, Source source) {
        return WeatherEvidenceCollector.base(place, metric)
                .provider("Open-Meteo").integration(WeatherEvidenceCollector.FORECAST_API)
                .kind(Kind.FORECAST).scope(Scope.MODEL_GRID).retrievedAt(source.fetchedAt);
    }

    private Source source(LocationLabel place) {
        if (place.code().length() == 2) return new Source(null, null, SCOPE_MISMATCH);
        if (collector.circuitOpen(WeatherEvidenceCollector.FORECAST_API)) return new Source(null, null, CIRCUIT_OPEN);
        try {
            ForecastDto forecast = weatherService.getForecast(place.code());
            if (!ForecastQuality.usable(forecast)) return new Source(null, null, STALE_EVIDENCE);
            return new Source(forecast.forecast(), forecast.fetchedAt(), null);
        } catch (RuntimeException unavailable) {
            return new Source(null, null, collector.unavailable(WeatherEvidenceCollector.FORECAST_API));
        }
    }

    private record Source(JsonNode root, OffsetDateTime fetchedAt, AlertSuppressionReason reason) {
        String hourlyUnit(String field) {
            return WeatherEvidenceCollector.unit(root.path("hourly_units"), field);
        }

        String dailyUnit(String field) {
            return WeatherEvidenceCollector.unit(root.path("daily_units"), field);
        }

        Reading daily(String metric, String field) {
            return new Reading(metric, value(root.path("daily").get(field), 0), dailyUnit(field), 1440);
        }
    }
}
