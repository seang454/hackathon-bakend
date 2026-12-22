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

    public static boolean inRange(Double n, double min, double max) {
        return n != null && n >= min && n <= max;
    }
}
