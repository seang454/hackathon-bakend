package rupp.co.weather.features.ai.service;

import rupp.co.weather.features.weather.service.ForecastQuality;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The forecast in a short form for the AI. The unit is part of every name, and a missing value is left out, never 0. */
final class ForecastSummary {

    private static final int DAYS = 7;
    private static final int HOURS = 24;

    private ForecastSummary() {}

    static List<Map<String, Object>> days(JsonNode forecast) {
        List<Map<String, Object>> out = new ArrayList<>();
        JsonNode daily = forecast == null ? null : forecast.get("daily");
        if (!ForecastQuality.dated(daily, DAYS)) return out;
        for (int i = 0; i < DAYS; i++) {
            LocalDate date = LocalDate.parse(daily.path("time").path(i).asString());
            Map<String, Object> day = new LinkedHashMap<>();
            day.put("date", date.toString());
            day.put("weekday", date.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH));
            put(day, "minTempC", daily.get("temperature_2m_min"), i);
            put(day, "maxTempC", daily.get("temperature_2m_max"), i);
            put(day, "rainMm", daily.get("precipitation_sum"), i);
            put(day, "rainChancePct", daily.get("precipitation_probability_max"), i);
            put(day, "strongestGustKmh", daily.get("wind_gusts_10m_max"), i);
            put(day, "maxUvIndex", daily.get("uv_index_max"), i);
            Double code = ForecastQuality.value(daily.get("weather_code"), i);
            if (code != null && code >= 95) day.put("thunderstormPossible", true);
            out.add(day);
        }
        return out;
    }

    static List<Map<String, Object>> hours(JsonNode forecast) {
        List<Map<String, Object>> out = new ArrayList<>();
        JsonNode hourly = forecast == null ? null : forecast.get("hourly");
        int start = ForecastQuality.currentHour(hourly);
        if (!ForecastQuality.continuous(hourly, start, HOURS)) return out;
        for (int i = start; i < start + HOURS; i++) {
            Map<String, Object> hour = new LinkedHashMap<>();
            hour.put("time", hourly.path("time").path(i).asString());
            put(hour, "tempC", hourly.get("temperature_2m"), i);
            put(hour, "rainMm", hourly.get("precipitation"), i);
            put(hour, "rainChancePct", hourly.get("precipitation_probability"), i);
            put(hour, "windKmh", hourly.get("wind_speed_10m"), i);
            out.add(hour);
        }
        return out;
    }

    private static void put(Map<String, Object> to, String name, JsonNode series, int i) {
        Double value = ForecastQuality.value(series, i);
        if (value != null) to.put(name, value);
    }
}
