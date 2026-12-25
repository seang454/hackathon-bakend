package rupp.co.weather.features.alerts.safety;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import rupp.co.weather.features.alerts.domain.WeatherAlert;
import rupp.co.weather.features.alerts.safety.AlertEvidence.Kind;
import rupp.co.weather.features.alerts.safety.AlertMessageRenderer.Content;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Checks all six AI fields against the deterministic text. Anything not positively supported is rejected.
 * Pattern checks cannot prove free text safe, which is why AI wording is also off by default and why the
 * "what is happening" sentence always comes from {@link AlertMessageRenderer}, even when this passes.
 */
@Component
@RequiredArgsConstructor
public class AlertAiGuardrail {

    private static final int MAX_LENGTH = 400;
    private static final Pattern NUMBER = Pattern.compile("\\d+(?:[.,]\\d+)*");
    private static final Pattern NUMBER_UNIT = Pattern.compile(
            "(\\d+(?:[.,]\\d+)*)\\s*(mm/day|mm|km/h|kph|mph|m/s|m³/s|m³/m³|µg/m³|°C|°F|%|cm|inch(?:es)?|metres?|meters?|m\\b"
                    + "|មីលីម៉ែត្រ|សង់ទីម៉ែត្រ|ម៉ែត្រ|អង្សាសេ|ភាគរយ|គីឡូម៉ែត្រ)");
    private static final Map<String, String> UNIT_NAMES = Map.of("kph", "km/h", "មីលីម៉ែត្រ", "mm", "អង្សាសេ", "°C",
            "ភាគរយ", "%", "ម៉ែត្រ", "m", "metre", "m", "metres", "m", "meter", "m", "meters", "m");
    private static final Pattern KHMER = Pattern.compile("[\\u1780-\\u17D3]");
    private static final Pattern PLACE_EN = Pattern.compile("\\b(?:in|at|near|around|across|for)\\s+(?:the\\s+)?([A-Z][A-Za-z']+)");
    private static final Pattern SEVERITY_WORD = Pattern.compile("\\b(INFO|ADVISORY|MODERATE|HIGH|EXTREME|CRITICAL|SEVERE)\\b");

    private static final Pattern ALARM = words("extreme", "severe", "catastroph\\w*", "emergenc\\w*", "deadly", "disast\\w*",
            "life-threatening", "devastat\\w*", "danger\\w*", "critical", "unprecedented", "fatal", "immediately");
    private static final List<String> ALARM_KH = List.of("ធ្ងន់ធ្ងរ", "អាសន្ន", "មហន្តរាយ", "គ្រោះមហន្តរាយ", "ស្លាប់", "ខ្លាំងបំផុត", "គ្រោះថ្នាក់", "ភ្លាម");
    private static final Pattern OBSERVED = words("measured", "observed", "recorded", "confirmed", "detected", "live reading");
    private static final List<String> OBSERVED_KH = List.of("វាស់បាន", "បានវាស់", "បានបញ្ជាក់", "សង្កេតឃើញ");
    private static final Pattern FORBIDDEN = words("official\\w*", "mowram", "ncdm", "ministry", "government", "authorit\\w*",
            "evacuat\\w*", "flee", "shelter\\w*", "flood\\w*", "storm\\w*", "typhoon\\w*", "tornado\\w*",
            "fungicide\\w*", "insecticide\\w*", "herbicide\\w*", "pesticide\\w*", "fertili[sz]er\\w*", "urea", "npk", "dap",
            "dose", "dosage", "litres?", "liters?", "kg", "ml", "grams?", "guarantee\\w*", "completely safe", "safe to",
            "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety", "hundred\\w*", "thousand\\w*", "double", "triple");
    private static final List<String> FORBIDDEN_KH = List.of("ផ្លូវការ", "ក្រសួង", "រដ្ឋាភិបាល", "អាជ្ញាធរ", "ជម្លៀស", "ភៀសខ្លួន",
            "ទឹកជំនន់", "ព្យុះ", "ថ្នាំសម្លាប់", "ជីអ៊ុយរ៉េ", "អ៊ុយរ៉េ", "ជីគីមី", "កម្រិតប្រើ", "លីត្រ", "គីឡូក្រាម", "ធានា", "សុវត្ថិភាពទាំងស្រុង",
            "ម្ភៃ", "សាមសិប", "សែសិប", "ហាសិប", "ហុកសិប", "ចិតសិប", "ប៉ែតសិប", "កៅសិប", "មួយរយ", "មួយពាន់");

    /** An explanation knows only the alert, so it may not speak about the future, medicine, or whether a place is safe. */
    private static final Pattern UNKNOWABLE = words("tomorrow", "tonight", "yesterday", "next week", "all week", "all day", "soon", "will (?:end|stop|last|continue|get|become|rise|drop|clear)",
            "medicines?", "medication\\w*", "drugs?", "tablets?", "pills?", "paracetamol", "ibuprofen", "aspirin", "chemicals?", "(?:is|are|it's) safe", "no (?:risk|danger)", "harmless");
    private static final List<String> UNKNOWABLE_KH = List.of("ស្អែក", "យប់នេះ", "ម្សិលមិញ", "សប្តាហ៍", "សប្ដាហ៍", "ពេញមួយថ្ងៃ", "ថ្នាំ", "គីមី", "មានសុវត្ថិភាព", "គ្មានហានិភ័យ", "គ្មានគ្រោះ");
    private static final Pattern MARKUP = Pattern.compile("[<>*#`\\[\\]{}|]|https?:|www\\.|@");

    private final AlertLocationResolver locations;

    /**
     * The explanation stands below the fixed text and stays when the alert is refreshed with a newer value, so it may
     * contain no digits at all. Empty when it may be shown, otherwise a short reason for the log.
     */
    public Optional<String> rejectExplanation(String en, String kh, WeatherAlert a) {
        if (blank(en) || en.length() > MAX_LENGTH || KHMER.matcher(en).find()) return Optional.of("bad_english_field");
        if (blank(kh) || kh.length() > MAX_LENGTH || !KHMER.matcher(kh).find()) return Optional.of("bad_khmer_field");
        String both = normalizeDigits(en + "\n" + kh);
        if (NUMBER.matcher(both).find()) return Optional.of("unsupported_number");
        if (MARKUP.matcher(both).find()) return Optional.of("markup");
        for (var p : locations.provinces()) {
            if (mentions(en, p.nameEn()) && !a.getLocationNameEn().contains(p.nameEn())) return Optional.of("wrong_location");
            if (mentions(kh, p.nameKh()) && !a.getLocationNameKh().contains(p.nameKh())) return Optional.of("wrong_location");
        }
        var places = PLACE_EN.matcher(en);
        while (places.find()) if (!a.getLocationNameEn().contains(places.group(1))) return Optional.of("wrong_location");
        if (SEVERITY_WORD.matcher(en).find()) return Optional.of("wrong_severity");
        if (ALARM.matcher(en).find() || containsAny(kh, ALARM_KH)) return Optional.of("exaggerated");
        if (OBSERVED.matcher(en).find() || containsAny(kh, OBSERVED_KH)) return Optional.of("estimate_called_observation");
        if (FORBIDDEN.matcher(en).find() || containsAny(kh, FORBIDDEN_KH)
                || UNKNOWABLE.matcher(en).find() || containsAny(kh, UNKNOWABLE_KH)) return Optional.of("unsupported_claim");
        return Optional.empty();
    }

    /** Empty when the AI text may be used, otherwise a short reason for the log. */
    public Optional<String> reject(Content ai, Content facts, AlertEvidence e) {
        if (ai == null) return Optional.of("malformed");
        List<String> english = java.util.Arrays.asList(ai.happeningEn(), ai.impactEn(), ai.solutionEn());
        List<String> khmer = java.util.Arrays.asList(ai.happeningKh(), ai.impactKh(), ai.solutionKh());
        for (String s : english) if (blank(s) || s.length() > MAX_LENGTH || KHMER.matcher(s).find()) return Optional.of("bad_english_field");
        for (String s : khmer) if (blank(s) || s.length() > MAX_LENGTH || !KHMER.matcher(s).find()) return Optional.of("bad_khmer_field");

        String en = normalizeDigits(String.join("\n", english));
        String kh = normalizeDigits(String.join("\n", khmer));
        String factText = normalizeDigits(String.join("\n", facts.happeningEn(), facts.happeningKh(), facts.impactEn(),
                facts.impactKh(), facts.solutionEn(), facts.solutionKh()));

        // Place names can contain digits (ទឹកល្អក់ទី ១); those are part of the name, not a measurement.
        String factNumbers = withoutPlace(factText, e);
        String aiNumbers = withoutPlace(en + "\n" + kh, e);
        if (!numbers(factNumbers).containsAll(numbers(aiNumbers))) return Optional.of("unsupported_number");
        if (!quantities(factNumbers).containsAll(quantities(aiNumbers))) return Optional.of("unsupported_unit");
        for (int i = 0; i < 3; i++) {
            if (!numbers(withoutPlace(normalizeDigits(english.get(i)), e)).equals(numbers(withoutPlace(normalizeDigits(khmer.get(i)), e)))) {
                return Optional.of("languages_disagree");
            }
        }
        String value = AlertMessageRenderer.format(e.primary());
        if (!normalizeDigits(ai.happeningEn()).contains(value) || !normalizeDigits(ai.happeningKh()).contains(value)) {
            return Optional.of("missing_measurement");
        }

        if (!ai.happeningEn().contains(e.locationNameEn()) || !ai.happeningKh().contains(e.locationNameKh())) return Optional.of("wrong_location");
        for (var p : locations.provinces()) {
            if (mentions(en, p.nameEn()) && !e.locationNameEn().contains(p.nameEn())) return Optional.of("wrong_location");
            if (mentions(kh, p.nameKh()) && !e.locationNameKh().contains(p.nameKh())) return Optional.of("wrong_location");
        }
        var places = PLACE_EN.matcher(en);
        while (places.find()) {
            if (!factText.contains(places.group(1))) return Optional.of("wrong_location");
        }

        var severities = SEVERITY_WORD.matcher(en);
        while (severities.find()) {
            if (e.severity() == null || !severities.group(1).equals(e.severity().name())) return Optional.of("wrong_severity");
        }
        if (e.severity() != AlertSeverity.EXTREME && (ALARM.matcher(en).find() || containsAny(kh, ALARM_KH))) return Optional.of("exaggerated");
        if (e.kind() != Kind.PROVIDER_REPORTED && (OBSERVED.matcher(en).find() || containsAny(kh, OBSERVED_KH))) {
            return Optional.of("estimate_called_observation");
        }
        if (FORBIDDEN.matcher(en).find() || containsAny(kh, FORBIDDEN_KH)) return Optional.of("unsupported_claim");
        return Optional.empty();
    }

    /** Khmer digits ០-៩ become 0-9 so both languages are compared as the same numbers. */
    public static String normalizeDigits(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (char c : s.toCharArray()) out.append(c >= '\u17E0' && c <= '\u17E9' ? (char) ('0' + c - '\u17E0') : c);
        return out.toString().replace('\u03BC', '\u00B5');
    }

    private static String withoutPlace(String text, AlertEvidence e) {
        return text.replace(normalizeDigits(e.locationNameEn()), " ").replace(normalizeDigits(e.locationNameKh()), " ");
    }

    private static Set<String> numbers(String text) {
        Set<String> found = new TreeSet<>();
        var m = NUMBER.matcher(text);
        while (m.find()) found.add(m.group().replace(",", ""));
        return found;
    }

    private static Set<String> quantities(String text) {
        Set<String> found = new HashSet<>();
        var m = NUMBER_UNIT.matcher(text);
        while (m.find()) found.add(m.group(1).replace(",", "") + " " + UNIT_NAMES.getOrDefault(m.group(2), m.group(2)));
        return found;
    }

    private static boolean mentions(String text, String name) {
        return name != null && !name.isBlank() && text.toLowerCase(Locale.ROOT).contains(name.toLowerCase(Locale.ROOT));
    }

    private static boolean containsAny(String text, List<String> words) {
        return words.stream().anyMatch(text::contains);
    }

    private static Pattern words(String... alternatives) {
        return Pattern.compile("\\b(?:" + String.join("|", alternatives) + ")\\b", Pattern.CASE_INSENSITIVE);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
