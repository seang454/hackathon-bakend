package rupp.co.weather.features.alerts.safety;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import rupp.co.weather.common.resilience.CircuitBreaker;
import rupp.co.weather.common.resilience.CircuitBreakerRegistry;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Corroboration;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Kind;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Reading;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Scope;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Verification;
import rupp.co.weather.features.alerts.safety.AlertLocationResolver.LocationLabel;
import rupp.co.weather.features.weather.dto.ForecastDto;
import rupp.co.weather.features.weather.repository.UvSnapshotRepository;
import rupp.co.weather.features.weather.repository.WeatherSnapshotRepository;
import rupp.co.weather.features.weather.service.ForecastQuality;
import rupp.co.weather.features.weather.service.WeatherService;
import tools.jackson.databind.JsonNode;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Set;

import static rupp.co.weather.features.weather.service.ForecastQuality.CAMBODIA;
import static rupp.co.weather.features.weather.service.ForecastQuality.value;

/**
 * Builds typed evidence straight from the provider payloads, including the unit each provider declared.
 * Province codes use DataEF, everything below a province uses the Open-Meteo grid cell; neither substitutes
 * for the other.
 */
@Component
@RequiredArgsConstructor
public class WeatherEvidenceCollector {

    public static final String FORECAST_API = "open-meteo-forecast";
    public static final String AIR_API = "open-meteo-air";
    public static final String MARINE_API = "open-meteo-marine";
    public static final String FLOOD_API = "open-meteo-flood";
    public static final String DATAEF_API = "dataef";

    private static final Set<String> COASTAL_PROVINCES = Set.of("18", "07", "23", "09");

    /** Open-Meteo field and its documented period: rain, gust and UV describe the preceding hour. */
    private record Field(String name, int periodMinutes) {
    }

    private static final Map<String, Field> HOURLY = Map.of(
            "TEMP_C", new Field("temperature_2m", 0),
            "PRECIP_MM", new Field("precipitation", 60),
            "WIND_KPH", new Field("wind_speed_10m", 0),
            "GUST_KPH", new Field("wind_gusts_10m", 60),
            "UV", new Field("uv_index", 60)
    );

    private final WeatherService weatherService;
    private final WeatherSnapshotRepository weatherSnapshots;
    private final UvSnapshotRepository uvSnapshots;
    private final CircuitBreakerRegistry breakers;
    private final AlertEvidenceValidator validator;

    /** Evidence or the reason there is none. Never both, never neither. */
    public record Result(AlertEvidence evidence, AlertSuppressionReason reason) {
        static Result of(AlertEvidence e) {
            return new Result(e, null);
        }

        static Result none(AlertSuppressionReason reason) {
            return new Result(null, reason);
        }
    }

    public boolean circuitOpen(String integration) {
        return integration != null && breakers.getOrCreate(integration).getState() == CircuitBreaker.State.OPEN;
    }

    public Result current(LocationLabel place, String metric) {
        Result found = place.code().length() == 2 ? fromDataEf(place, metric)
                : "PM25".equals(metric) ? airQuality(place) : fromHourlyModel(place, metric);
        return validated(found);
    }

    /** Validates against the current time and attaches the expiry. */
    public Result validated(Result found) {
        if (found.evidence() == null) return found;
        AlertEvidence e = validator.withExpiry(found.evidence());
        return validator.validate(e, OffsetDateTime.now()).map(Result::none).orElseGet(() -> Result.of(e));
    }

    private Result fromHourlyModel(LocationLabel place, String metric) {
        Field field = HOURLY.get(metric);
        if (field == null) return Result.none(AlertSuppressionReason.MISSING_EVIDENCE);
        if (circuitOpen(FORECAST_API)) return Result.none(AlertSuppressionReason.CIRCUIT_OPEN);
        ForecastDto forecast;
        try {
            forecast = weatherService.getForecast(place.code());
        } catch (RuntimeException unavailable) {
            return Result.none(unavailable(FORECAST_API));
        }
        if (forecast == null || forecast.forecast() == null) return Result.none(AlertSuppressionReason.SOURCE_UNAVAILABLE);
        if (forecast.stale()) return Result.none(AlertSuppressionReason.STALE_EVIDENCE);
        return hourly(place, metric, field, forecast.forecast(), forecast.fetchedAt(), FORECAST_API);
    }

    private Result airQuality(LocationLabel place) {
        if (circuitOpen(AIR_API)) return Result.none(AlertSuppressionReason.CIRCUIT_OPEN);
        try {
            JsonNode air = weatherService.getLocalAirQuality(place.code());
            if (air == null) return Result.none(AlertSuppressionReason.SOURCE_UNAVAILABLE);
            return hourly(place, "PM25", new Field("pm2_5", 0), air, retrievedAt(air), AIR_API);
        } catch (RuntimeException unavailable) {
            return Result.none(unavailable(AIR_API));
        }
    }

    private Result hourly(LocationLabel place, String metric, Field field, JsonNode root,
                          OffsetDateTime retrievedAt, String integration) {
        JsonNode hourly = root.path("hourly");
        int index = ForecastQuality.currentHour(hourly);
        if (index < 0) return Result.none(AlertSuppressionReason.INCOMPLETE_SERIES);
        OffsetDateTime hour = LocalDateTime.parse(hourly.path("time").path(index).asString()).atZone(CAMBODIA).toOffsetDateTime();
        return Result.of(base(place, metric)
                .provider("Open-Meteo").integration(integration).kind(Kind.MODEL_ESTIMATE).scope(Scope.MODEL_GRID)
                .primary(new Reading(metric, value(hourly.get(field.name()), index),
                        unit(root.path("hourly_units"), field.name()), field.periodMinutes()))
                .validFrom(hour.minusMinutes(field.periodMinutes())).validTo(hour)
                .retrievedAt(retrievedAt).build());
    }

    private Result fromDataEf(LocationLabel place, String metric) {
        if (circuitOpen(DATAEF_API)) return Result.none(AlertSuppressionReason.CIRCUIT_OPEN);
        var snapshot = weatherSnapshots.findTopByProvinceCodeOrderByFetchedAtDesc(place.code()).orElse(null);
        Reading reading;
        String updated;
        OffsetDateTime fetched;
        if ("UV".equals(metric)) {
            var uv = uvSnapshots.findTopByProvinceCodeOrderByFetchedAtDesc(place.code()).orElse(null);
            if (uv == null) return Result.none(AlertSuppressionReason.MISSING_EVIDENCE);
            reading = new Reading("UV", uv.getUv(), "UV Index", null);
            updated = uv.getLastUpdated();
            fetched = uv.getFetchedAt();
        } else if (snapshot == null) {
            return Result.none(AlertSuppressionReason.MISSING_EVIDENCE);
        } else {
            // DataEF puts the unit in the field name. Neither DataEF nor WeatherAPI.com, which it relays,
            // documents the period precip_mm covers, so that period stays unknown and validation rejects it.
            reading = switch (metric) {
                case "TEMP_C" -> new Reading(metric, snapshot.getTempC(), "°C", 0);
                case "WIND_KPH" -> new Reading(metric, snapshot.getWindKph(), "km/h", null);
                case "GUST_KPH" -> new Reading(metric, snapshot.getGustKph(), "km/h", null);
                case "PRECIP_MM" -> new Reading(metric, snapshot.getPrecipMm(), "mm", null);
                default -> null;
            };
            // DataEF air quality has no observation time at all, so PM2.5 is not available as evidence.
            if (reading == null) return Result.none(AlertSuppressionReason.MISSING_TIMESTAMP);
            updated = snapshot.getLastUpdated();
            fetched = snapshot.getFetchedAt();
        }
        return Result.of(base(place, metric)
                .provider("DataEF").integration(DATAEF_API).kind(Kind.PROVIDER_REPORTED).scope(Scope.PROVINCE)
                .primary(reading).observedAt(ForecastQuality.providerTime(updated)).retrievedAt(fetched).build());
    }

    /** Peak wave height over a complete 24-hour forecast from a sea cell close to a coastal location. */
    public Result coastalWave(LocationLabel place) {
        if (!COASTAL_PROVINCES.contains(place.provinceCode()) || place.code().length() == 2) {
            return Result.none(AlertSuppressionReason.SCOPE_MISMATCH);
        }
        if (circuitOpen(MARINE_API)) return Result.none(AlertSuppressionReason.CIRCUIT_OPEN);
        JsonNode marine;
        try {
            var safety = weatherService.getMarineSafety(place.code());
            marine = safety == null ? null : safety.rawMarine();
        } catch (RuntimeException unavailable) {
            return Result.none(unavailable(MARINE_API));
        }
        if (marine == null) return Result.none(AlertSuppressionReason.SOURCE_UNAVAILABLE);
        if (!near(place, marine, validator.properties().getMarineMaxCellDistanceKm())) {
            return Result.none(AlertSuppressionReason.SCOPE_MISMATCH);
        }
        JsonNode hourly = marine.path("hourly");
        int start = ForecastQuality.currentHour(hourly);
        if (!ForecastQuality.continuous(hourly, start, 24)) return Result.none(AlertSuppressionReason.INCOMPLETE_SERIES);
        double peak = 0;
        for (int i = start; i < start + 24; i++) {
            Double wave = value(hourly.get("wave_height"), i);
            if (wave == null) return Result.none(AlertSuppressionReason.INCOMPLETE_SERIES);
            if (wave < 0) return Result.none(AlertSuppressionReason.PHYSICALLY_INVALID);
            peak = Math.max(peak, wave);
        }
        OffsetDateTime from = LocalDateTime.now(CAMBODIA).truncatedTo(ChronoUnit.HOURS).atZone(CAMBODIA).toOffsetDateTime();
        return validated(Result.of(base(place, "COASTAL_WAVE")
                .provider("Open-Meteo Marine").integration(MARINE_API).kind(Kind.FORECAST).scope(Scope.MARINE_GRID)
                .primary(new Reading("WAVE_HEIGHT_M", peak, unit(marine.path("hourly_units"), "wave_height"), 1440))
                .validFrom(from).validTo(from.plusHours(24)).retrievedAt(retrievedAt(marine)).build()));
    }

    public AlertSuppressionReason unavailable(String integration) {
        return circuitOpen(integration) ? AlertSuppressionReason.CIRCUIT_OPEN : AlertSuppressionReason.SOURCE_UNAVAILABLE;
    }

    static AlertEvidence.AlertEvidenceBuilder base(LocationLabel place, String metric) {
        return AlertEvidence.builder()
                .locationCode(place.code()).locationNameEn(place.nameEn()).locationNameKh(place.nameKh())
                .metric(metric).verification(Verification.VERIFIED).corroboration(Corroboration.SINGLE_SOURCE)
                .ruleVersion(AlertSafetyProperties.RULE_VERSION);
    }

    /** The unit the provider declared, or null. Only spelling is normalised, never the meaning. */
    static String unit(JsonNode units, String field) {
        JsonNode declared = units.path(field);
        if (!declared.isString()) return null;
        String text = declared.asString().trim().replace('\u03BC', '\u00B5');
        return text.isEmpty() && field.startsWith("uv_index") ? "UV Index" : text;
    }

    static OffsetDateTime retrievedAt(JsonNode payload) {
        try {
            return OffsetDateTime.parse(payload.path("retrievedAt").asString(""));
        } catch (java.time.format.DateTimeParseException missing) {
            return null;
        }
    }

    static boolean near(LocationLabel place, JsonNode cell, double maxKm) {
        Double lat = number(cell.path("latitude"));
        Double lng = number(cell.path("longitude"));
        if (lat == null || lng == null || place.lat() == null || place.lng() == null) return false;
        return distanceKm(place.lat(), place.lng(), lat, lng) <= maxKm;
    }

    static double distanceKm(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.pow(Math.sin(dLng / 2), 2);
        return 12742 * Math.asin(Math.sqrt(a));
    }

    private static Double number(JsonNode n) {
        return n.isNumber() && Double.isFinite(n.asDouble()) ? n.asDouble() : null;
    }
}
