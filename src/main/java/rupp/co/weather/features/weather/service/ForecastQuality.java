package rupp.co.weather.features.weather.service;

import rupp.co.weather.features.weather.dto.ForecastDto;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

public final class ForecastQuality {
    private ForecastQuality() {}
    public static final ZoneId CAMBODIA = ZoneId.of("Asia/Phnom_Penh");

    public static boolean fresh(OffsetDateTime time) {
        OffsetDateTime now = OffsetDateTime.now();
        return time != null && time.isAfter(now.minusHours(2)) && !time.isAfter(now.plusMinutes(5));
    }

    private static final java.time.format.DateTimeFormatter PROVIDER_TIME =
            java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd H:mm[:ss]");

    /**
     * Parses DataEF last_updated. DataEF relays WeatherAPI.com, which documents the field as the local time of
     * the place, so a value without an offset is Cambodia time. Returns null when it cannot be read.
     */
    public static OffsetDateTime providerTime(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String text = raw.trim();
        try {
            if (text.matches(".*T.*(Z|[+-]\\d{2}:?\\d{2})$")) return OffsetDateTime.parse(text);
            return LocalDateTime.parse(text.replace('T', ' '), PROVIDER_TIME).atZone(CAMBODIA).toOffsetDateTime();
        } catch (java.time.format.DateTimeParseException unreadable) {
            return null;
        }
    }

    public static boolean usable(ForecastDto forecast) {
        return forecast != null && !forecast.stale() && fresh(forecast.fetchedAt())
                && forecast.forecast() != null && forecast.forecast().isObject();
    }

    public static int currentHour(JsonNode hourly) {
        if (hourly == null) return -1;
        String hour = LocalDateTime.now(CAMBODIA).truncatedTo(ChronoUnit.HOURS).toString();
        JsonNode times = hourly.path("time");
        for (int i = 0; i < times.size(); i++) {
            if (hour.equals(times.path(i).asString(""))) return i;
        }
        return -1;
    }

    public static boolean dated(JsonNode daily, int days) {
        if (daily == null) return false;
        LocalDate today = LocalDate.now(CAMBODIA);
        for (int i = 0; i < days; i++) {
            if (!today.plusDays(i).toString().equals(daily.path("time").path(i).asString(""))) return false;
        }
        return true;
    }

    public static Double value(JsonNode series, int index) {
        if (series == null || !series.isArray() || index < 0) return null;
        JsonNode n = series.path(index);
        return n.isNumber() && Double.isFinite(n.asDouble()) ? n.asDouble() : null;
    }

    public static boolean continuous(JsonNode hourly, int start, int length) {
        if (start < 0) return false;
        LocalDateTime now = LocalDateTime.now(CAMBODIA).truncatedTo(ChronoUnit.HOURS);
        for (int i = 0; i < length; i++) {
            if (!now.plusHours(i).toString().equals(hourly.path("time").path(start + i).asString(""))) return false;
        }
        return true;
    }

    public static void requireForecast(JsonNode root) {
        JsonNode hourly = root.path("hourly");
        JsonNode daily = root.path("daily");
        int start = currentHour(hourly);
        if (!dated(daily, 7) || !continuous(hourly, start, 48)
                || !"°C".equals(root.path("hourly_units").path("temperature_2m").asString(""))
                || !"mm".equals(root.path("daily_units").path("precipitation_sum").asString(""))
                || !"km/h".equals(root.path("hourly_units").path("wind_speed_10m").asString(""))) {
            throw new IllegalArgumentException("Unexpected forecast dates or units");
        }
        for (int i = 0; i < 7; i++) {
            Double rain = value(daily.get("precipitation_sum"), i);
            if (rain == null || rain < 0) throw new IllegalArgumentException("Incomplete daily precipitation");
        }
        for (int i = start; i < start + 48; i++) {
            if (value(hourly.get("temperature_2m"), i) == null
                    || !inRange(value(hourly.get("precipitation_probability"), i), 0, 100)
                    || !inRange(value(hourly.get("wind_speed_10m"), i), 0, Double.MAX_VALUE)) {
                throw new IllegalArgumentException("Incomplete hourly forecast");
            }
        }
    }

    public static boolean inRange(Double n, double min, double max) {
        return n != null && n >= min && n <= max;
    }
}
