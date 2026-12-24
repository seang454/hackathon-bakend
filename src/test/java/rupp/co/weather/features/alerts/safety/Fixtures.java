package rupp.co.weather.features.alerts.safety;

import rupp.co.weather.common.resilience.CircuitBreakerRegistry;
import rupp.co.weather.features.agriculture.domain.CropProfile;
import rupp.co.weather.features.alerts.safety.AlertEvidence.*;
import rupp.co.weather.features.alerts.safety.AlertLocationResolver.LocationLabel;
import rupp.co.weather.features.weather.dto.ForecastDto;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static rupp.co.weather.features.weather.service.ForecastQuality.CAMBODIA;

/** Invented values only. No provider is ever called from a test. */
public final class Fixtures {
    public static final ObjectMapper JSON = new ObjectMapper();
    public static final LocationLabel TUEK_LAK = new LocationLabel("120404", "12",
            "Tuek L'ak Ti Muoy, Phnom Penh", "ទឹកល្អក់ទី ១, រាជធានីភ្នំពេញ", 11.56, 104.90);
    public static final LocationLabel PHNOM_PENH = new LocationLabel("12", "12", "Phnom Penh", "រាជធានីភ្នំពេញ", 11.55, 104.9);
    public static final LocationLabel COAST = new LocationLabel("180101", "18", "Muoy, Preah Sihanouk", "មួយ, ខេត្តព្រះសីហនុ", 10.6, 103.5);
    public static final CropProfile RICE = CropProfile.builder().code("RICE_WET").nameEn("Wet-season rice").nameKh("ស្រូវវស្សា")
            .minTempC(20).maxTempC(36).maxSprayWindKph(15).dailyWaterNeedMm(6).minSoilMoisture(.28).build();
    public static final CropProfile CASSAVA = CropProfile.builder().code("CASSAVA").nameEn("Cassava").nameKh("ដំឡូងមី")
            .minTempC(18).maxTempC(38).maxSprayWindKph(18).dailyWaterNeedMm(4).minSoilMoisture(.15).build();

    private Fixtures() {
    }

    public static OffsetDateTime at(int hour) {
        return LocalDate.now(CAMBODIA).atTime(hour, 0).atZone(CAMBODIA).toOffsetDateTime();
    }

    /** A dry, calm, ordinary day: 30 °C, no rain, light wind. Tests change only what they are about. */
    public static ObjectNode dryDay() {
        ObjectNode root = JSON.createObjectNode();
        root.put("latitude", 11.56).put("longitude", 104.9);
        ObjectNode hu = root.putObject("hourly_units");
        hu.put("temperature_2m", "°C").put("precipitation", "mm").put("wind_speed_10m", "km/h").put("wind_gusts_10m", "km/h")
                .put("uv_index", "").put("precipitation_probability", "%").put("relative_humidity_2m", "%").put("soil_moisture_3_to_9cm", "m³/m³");
        ObjectNode du = root.putObject("daily_units");
        du.put("temperature_2m_min", "°C").put("temperature_2m_max", "°C").put("precipitation_sum", "mm")
                .put("precipitation_probability_max", "%").put("wind_gusts_10m_max", "km/h").put("et0_fao_evapotranspiration", "mm");
        ObjectNode hourly = root.putObject("hourly");
        ArrayNode time = hourly.putArray("time");
        LocalDateTime start = LocalDate.now(CAMBODIA).atStartOfDay();
        for (int i = 0; i < 168; i++) time.add(start.plusHours(i).toString());
        fill(root, "hourly", "temperature_2m", 30, 168);
        fill(root, "hourly", "precipitation", 0, 168);
        fill(root, "hourly", "wind_speed_10m", 6, 168);
        fill(root, "hourly", "wind_gusts_10m", 14, 168);
        fill(root, "hourly", "uv_index", 4, 168);
        fill(root, "hourly", "precipitation_probability", 5, 168);
        fill(root, "hourly", "relative_humidity_2m", 60, 168);
        fill(root, "hourly", "soil_moisture_3_to_9cm", .35, 168);
        ObjectNode daily = root.putObject("daily");
        ArrayNode days = daily.putArray("time");
        for (int i = 0; i < 7; i++) days.add(LocalDate.now(CAMBODIA).plusDays(i).toString());
        fill(root, "daily", "temperature_2m_min", 24, 7);
        fill(root, "daily", "temperature_2m_max", 33, 7);
        fill(root, "daily", "precipitation_sum", 0, 7);
        fill(root, "daily", "precipitation_probability_max", 5, 7);
        fill(root, "daily", "wind_gusts_10m_max", 22, 7);
        fill(root, "daily", "et0_fao_evapotranspiration", 2, 7);
        fill(root, "daily", "daylight_duration", 42_000, 7);
        return root;
    }

    public static void fill(ObjectNode root, String block, String field, double value, int size) {
        ArrayNode a = ((ObjectNode) root.get(block)).putArray(field);
        for (int i = 0; i < size; i++) a.add(value);
    }

    public static ObjectNode river(double... discharge) {
        ObjectNode root = JSON.createObjectNode();
        root.put("latitude", 11.56).put("longitude", 104.9).put("retrievedAt", OffsetDateTime.now().toString());
        root.putObject("daily_units").put("river_discharge", "m³/s");
        ObjectNode daily = root.putObject("daily");
        ArrayNode days = daily.putArray("time");
        ArrayNode flow = daily.putArray("river_discharge");
        for (int i = 0; i < 7; i++) {
            days.add(LocalDate.now(CAMBODIA).plusDays(i).toString());
            flow.add(discharge[Math.min(i, discharge.length - 1)]);
        }
        return root;
    }

    public static ObjectNode sea(double height, int hours) {
        ObjectNode root = JSON.createObjectNode();
        root.put("latitude", 10.6).put("longitude", 103.5).put("retrievedAt", OffsetDateTime.now().toString());
        root.putObject("hourly_units").put("wave_height", "m");
        ObjectNode hourly = root.putObject("hourly");
        ArrayNode time = hourly.putArray("time");
        ArrayNode wave = hourly.putArray("wave_height");
        LocalDateTime now = LocalDateTime.now(CAMBODIA).truncatedTo(ChronoUnit.HOURS);
        for (int i = 0; i < hours; i++) {
            time.add(now.plusHours(i).toString());
            wave.add(height);
        }
        return root;
    }

    public static ForecastDto forecast(LocationLabel p, ObjectNode root) {
        return new ForecastDto(p.code(), "commune", p.nameEn(), p.nameKh(), p.lat(), p.lng(), "test", OffsetDateTime.now(), false, root);
    }

    public static FloodBaseline baseline() {
        return FloodBaseline.builder().locationCode("120404").calendarMonth(LocalDate.now(CAMBODIA).getMonthValue()).riverName("Test river")
                .segmentLat(11.56).segmentLng(104.9).dischargeP90M3s(30_000.).dischargeP99M3s(45_000.).minRelativeIncrease(.2)
                .corroboratingRain7dMm(80.).yearsOfRecord(30).source("synthetic").validatedBy("test").validatedAt(OffsetDateTime.now()).build();
    }

    /** Valid Open-Meteo evidence describing the hour before {@code now}. */
    public static AlertEvidence evidence(String metric, double value, String unit, Integer period, AlertSeverity severity, OffsetDateTime now) {
        AlertEvidence e = WeatherEvidenceCollector.base(TUEK_LAK, metric).provider("Open-Meteo")
                .integration(WeatherEvidenceCollector.FORECAST_API).kind(Kind.MODEL_ESTIMATE).scope(Scope.MODEL_GRID)
                .primary(new Reading(metric, value, unit, period)).supporting(List.of())
                .validFrom(now.minusHours(1)).validTo(now).retrievedAt(now).severity(severity).build();
        return validator(new AlertSafetyProperties()).withExpiry(e);
    }

    public static AlertEvidence rain(double mm, AlertSeverity severity, OffsetDateTime now) {
        return evidence("PRECIP_MM", mm, "mm", 60, severity, now);
    }

    public static AlertEvidenceValidator validator(AlertSafetyProperties p) {
        return new AlertEvidenceValidator(p);
    }

    public static CircuitBreakerRegistry breakers() {
        return new CircuitBreakerRegistry();
    }
}
