package rupp.co.weather.common.cleaning;

import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shared data-cleaning utilities for external open data (DataEF, Open-Meteo, ODC).
 */
public final class DataCleaner {

    public static final double CAMBODIA_MIN_LAT = 9.5;
    public static final double CAMBODIA_MAX_LAT = 15.5;
    public static final double CAMBODIA_MIN_LNG = 101.5;
    public static final double CAMBODIA_MAX_LNG = 108.5;

    private static final Pattern DECIMAL_PATTERN = Pattern.compile("^-?\\d+(\\.\\d+)?$");
    private static final Pattern DMS_PATTERN = Pattern.compile(
            "([NSEW])?\\s*(\\d+)\\D+(\\d+)\\D+([\\d.]+)\\D*([NSEW])?",
            Pattern.CASE_INSENSITIVE
    );
    private static final Set<String> MISSING_TOKENS = Set.of("not found", "null", "n/a", "na", "-");

    private DataCleaner() {
    }

    public enum Axis {
        LAT, LNG
    }

    public static String cleanText(String raw) {
        if (raw == null) {
            return null;
        }
        String collapsed = raw.trim().replaceAll("\\s+", " ");
        if (collapsed.isEmpty() || MISSING_TOKENS.contains(collapsed.toLowerCase())) {
            return null;
        }
        return collapsed;
    }

    /**
     * Normalizes Cambodian admin codes (2=Province, 4=District, 6=Commune, 8=Village)
     * by restoring stripped leading zeros on odd-length codes.
     */
    public static String normalizeAdminCode(Object rawCode) {
        if (rawCode == null) {
            return null;
        }
        String digits = String.valueOf(rawCode).trim().replaceAll("\\D", "");
        if (digits.isEmpty()) {
            return null;
        }
        return digits.length() % 2 == 1 ? "0" + digits : digits;
    }

    public static String padCode(String rawCode, int targetLength) {
        if (rawCode == null) {
            return null;
        }
        String digits = rawCode.trim().replaceAll("\\D", "");
        if (digits.isEmpty()) {
            return null;
        }
        while (digits.length() < targetLength) {
            digits = "0" + digits;
        }
        return digits;
    }

    /**
     * Parses a decimal number or DMS coordinate string and validates it lies within Cambodia bounds.
     */
    public static Double parseCoordinate(Object value, Axis axis) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number num) {
            return validateCoord(num.doubleValue(), axis);
        }
        String str = cleanText(String.valueOf(value));
        if (str == null) {
            return null;
        }
        if (DECIMAL_PATTERN.matcher(str).matches()) {
            return validateCoord(Double.parseDouble(str), axis);
        }
        Matcher matcher = DMS_PATTERN.matcher(str);
        if (!matcher.find()) {
            return null;
        }
        String hemi = matcher.group(1) != null ? matcher.group(1)
                : (matcher.group(5) != null ? matcher.group(5) : "");
        double deg = Double.parseDouble(matcher.group(2));
        double min = Double.parseDouble(matcher.group(3));
        double sec = Double.parseDouble(matcher.group(4));
        if (min >= 60.0 || sec >= 60.0) {
            return null;
        }
        double decimal = deg + min / 60.0 + sec / 3600.0;
        if ("S".equalsIgnoreCase(hemi) || "W".equalsIgnoreCase(hemi)) {
            decimal = -decimal;
        }
        return validateCoord(decimal, axis);
    }

    public static Double validateCoord(double value, Axis axis) {
        if (!Double.isFinite(value)) {
            return null;
        }
        if (axis == Axis.LAT && (value < CAMBODIA_MIN_LAT || value > CAMBODIA_MAX_LAT)) {
            return null;
        }
        if (axis == Axis.LNG && (value < CAMBODIA_MIN_LNG || value > CAMBODIA_MAX_LNG)) {
            return null;
        }
        return round6(value);
    }

    public static double round6(double value) {
        return Math.round(value * 1_000_000.0) / 1_000_000.0;
    }
}
