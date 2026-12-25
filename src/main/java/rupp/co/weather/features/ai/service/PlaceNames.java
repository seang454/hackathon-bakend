package rupp.co.weather.features.ai.service;

import rupp.co.weather.features.location.dto.LocationSearchResultDto;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Finds the provinces, districts, communes and villages named in a question.
 * Several hundred communes share a name, and many Khmer names are also ordinary words ("new", "field", "mango"). So a
 * short or ordinary name only counts next to a word such as ឃុំ or "commune", a village only counts next to ភូមិ or
 * "village", and a shared name is never guessed.
 */
final class PlaceNames {

    static final int MAX_PLACES = 3;
    private static final int MAX_VILLAGE_WORDS = 5;

    /** {@code unclear} holds places that share the name in the question; {@code rest} is the question without place names. */
    record Found(List<LocationSearchResultDto> places, List<LocationSearchResultDto> unclear, String rest) {}

    private record Entry(String key, boolean khmer, List<LocationSearchResultDto> places) {}

    private record Hit(Entry entry, int start, String level) {}

    /** A village name in the text, and every village called so. */
    private record Named(int start, int end, List<LocationSearchResultDto> same) {}

    /** Usual spellings that differ from the ones in the national data. */
    private static final Map<String, String> ALIASES = Map.ofEntries(
            Map.entry("siem reap", "17"), Map.entry("siemreap", "17"), Map.entry("siem reab", "17"),
            Map.entry("sihanoukville", "18"), Map.entry("preah sihanouk", "18"), Map.entry("sihanouk ville", "18"), Map.entry("kampong som", "18"),
            Map.entry("phnompenh", "12"), Map.entry("battambong", "02"), Map.entry("kampong thum", "06"),
            Map.entry("kaoh kong", "09"), Map.entry("kohkong", "09"), Map.entry("kracheh", "10"), Map.entry("kratié", "10"),
            Map.entry("mondulkiri", "11"), Map.entry("mondolkiri", "11"), Map.entry("mondol kiri", "11"),
            Map.entry("prey veaeng", "14"), Map.entry("pousat", "15"), Map.entry("ratanakiri", "16"), Map.entry("rattanakiri", "16"), Map.entry("ratanak kiri", "16"),
            Map.entry("stueng traeng", "19"), Map.entry("takaev", "21"), Map.entry("oddar meanchey", "22"), Map.entry("oddor meanchey", "22"),
            Map.entry("kaeb", "23"), Map.entry("tbong khmum", "25"), Map.entry("tbaung khmum", "25"), Map.entry("ខេត្តសៀមរាប", "17"),
            Map.entry("កំពង់សោម", "18"), Map.entry("ក្រុងព្រះសីហនុ", "18"),
            Map.entry("poipet", "0110"), Map.entry("poi pet", "0110"), Map.entry("sisophon", "0106"), Map.entry("takhmao", "0811"), Map.entry("ta khmao", "0811"),
            Map.entry("daun penh", "1202"), Map.entry("don penh", "1202"), Map.entry("tuol kork", "1204"), Map.entry("toul kork", "1204"),
            Map.entry("sen sok", "1208"), Map.entry("chroy changvar", "1211"), Map.entry("boeung keng kang", "1213"));

    /** What a level word before or after the name says about it. */
    private static final Map<String, String> LEVELS = Map.ofEntries(
            Map.entry("ឃុំ", "commune"), Map.entry("សង្កាត់", "commune"), Map.entry("ស្រុក", "district"), Map.entry("ខណ្ឌ", "district"),
            Map.entry("ទីក្រុង", ""), Map.entry("ក្រុង", "district"), Map.entry("ខេត្ត", "province"), Map.entry("រាជធានី", "province"),
            Map.entry("commune", "commune"), Map.entry("khum", "commune"), Map.entry("sangkat", "commune"),
            Map.entry("district", "district"), Map.entry("srok", "district"), Map.entry("khan", "district"), Map.entry("krong", "district"),
            Map.entry("province", "province"), Map.entry("khet", "province"), Map.entry("city", ""), Map.entry("town", ""));
    private static final Set<String> BEFORE_EN = Set.of("in", "at", "near", "around", "from");
    private static final List<String> BEFORE_KH = List.of("នៅ", "ក្នុង");
    /** Khmer names that begin with an everyday word: water, soil, field, road, forest, mango, market and so on. */
    private static final List<String> EVERYDAY_KH = List.of("ទឹក", "ដី", "ស្រែ", "ផ្លូវ", "ព្រៃ", "វាល", "ស្វាយ", "ដើម", "ផ្សារ", "បឹង", "ស្លា", "ដូង",
            "ទន្លេ", "ភ្នំ", "កោះ", "ស្ពាន", "ចំការ", "ចម្ការ");
    /** Words that stand next to a name without being part of it. They show where a name written in small letters ends. */
    private static final Set<String> COMMON = Set.copyOf(List.of(("a an the my our your their his her its this that these those every any some all "
            + "in at near around from of on by to for with and or but if not is are was were be will would can could should may might must "
            + "do does did has have had get gets go i we you they he she it me us them there here please tell show give check compare about between "
            + "today tonight tomorrow now soon later next last week weekend month year day days hour hours morning afternoon evening night "
            + "what when where which who why how much many weather rain rains raining rainy rainfall forecast flood floods flooded flooding "
            + "storm storms wind windy hot cold dry wet heat uv air aqi temperature humidity farm farmer farmers farming rice crop crops field fields "
            + "spray plant water harvest people safe village phum city town district commune province "
            + "because then than also too very good bad best better high low strong heavy light still again during after before until since while "
            + "grow growing plant planting spraying watering drying risk warning alert alerts area region river road market land soil hectare hectares "
            + "want need know like visit travel trip live living stay work").split(" ")));
    private static final String VILLAGE_KH = "ភូមិ";
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\d&&[^\\x{1780}-\\x{17FF}]]+");

    private final List<Entry> entries;
    private final Map<String, List<LocationSearchResultDto>> villages = new HashMap<>();
    private final Map<String, LocationSearchResultDto> byCode = new HashMap<>();
    private final Map<String, String> provinceNames = new HashMap<>(); // name and code

    PlaceNames(Collection<LocationSearchResultDto> all) {
        Map<String, List<LocationSearchResultDto>> byName = new LinkedHashMap<>();
        for (LocationSearchResultDto p : all) {
            byCode.put(p.code(), p);
            if (p.level().equals("village")) {
                for (String name : List.of(normalize(p.nameEn()), normalize(p.nameKh()))) {
                    String bare = withoutVillage(name); // "Phum Thmei" and "Thmei" are the same name
                    add(villages, bare, p);
                    if (bare.length() < 3) add(villages, name, p); // "Village 1"
                }
                continue;
            }
            add(byName, normalize(p.nameEn()), p);
            add(byName, normalize(p.nameKh()).replaceFirst("^(រាជធានី|ខេត្ត)", ""), p);
        }
        ALIASES.forEach((name, code) -> add(byName, normalize(name), byCode.get(code)));
        byName.forEach((name, same) -> {
            same.stream().filter(p -> p.level().equals("province")).findFirst().ifPresent(p -> provinceNames.put(name, p.code()));
        });
        entries = byName.entrySet().stream()
                .map(e -> new Entry(e.getKey(), isKhmer(e.getKey().charAt(0)), e.getValue()))
                .sorted(Comparator.comparingInt((Entry e) -> e.key().length()).reversed()).toList();
    }

    static String withoutVillage(String normalized) {
        return normalized.replaceFirst("^(phum |ភូមិ ?)", "");
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    LocationSearchResultDto place(String code) {
        return byCode.get(code);
    }

    private static boolean isProvince(List<LocationSearchResultDto> same) {
        return same.stream().anyMatch(p -> p.level().equals("province"));
    }

    private static void add(Map<String, List<LocationSearchResultDto>> byName, String key, LocationSearchResultDto place) {
        if (place == null || key.length() < 2) return;
        var same = byName.computeIfAbsent(key, k -> new ArrayList<>());
        if (!same.contains(place)) same.add(place);
    }

    /** @param chosenCode the place selected on the page; it decides only between places that share a name */
    Found find(String question, String chosenCode) {
        String cased = tidy(question);
        StringBuilder text = new StringBuilder(normalize(question));
        // Villages first, so that the commune Samraong is not read out of "Samraong Chen village".
        List<Named> named = villagesIn(text.toString(), cased);
        named.forEach(v -> hide(text, v.start(), v.end()));

        String plain = text.toString();
        List<Hit> hits = new ArrayList<>();
        for (Entry e : entries) {
            for (int at = text.indexOf(e.key()); at >= 0; at = text.indexOf(e.key(), at + 1)) {
                boolean beforeItsProvince = beforeItsProvince(plain, e, at + e.key().length());
                String level = accepted(text, e, at);
                if (level == null && beforeItsProvince && wholeWord(plain, at, at + e.key().length())) level = "";
                if (level == null || level.isEmpty() && !beforeItsProvince && partOfALongerName(cased, text.toString(), e, at)) continue;
                hits.add(new Hit(e, at, level));
                hide(text, at, at + e.key().length());
            }
        }
        hits.sort(Comparator.comparingInt(Hit::start));

        List<LocationSearchResultDto> places = new ArrayList<>();
        List<Hit> shared = new ArrayList<>();
        for (Hit hit : hits) {
            LocationSearchResultDto only = hit.entry().places().size() == 1 ? hit.entry().places().getFirst()
                    : hit.level().isEmpty() || hit.level().equals("province")
                    ? hit.entry().places().stream().filter(p -> p.level().equals("province")).findFirst().orElse(null) : null;
            if (only == null) shared.add(hit);
            else if (!places.contains(only)) places.add(only);
        }
        List<LocationSearchResultDto> unclear = new ArrayList<>();
        // Twice, because a name that is settled later in the text can decide an earlier one: "Kokir in Memut".
        List<Hit> open = new ArrayList<>();
        for (Hit hit : shared) {
            List<LocationSearchResultDto> choices = new ArrayList<>();
            settle(hit.entry().places(), hit.level(), chosenCode, places, choices);
            if (!choices.isEmpty()) open.add(hit);
        }
        for (Hit hit : open) settle(hit.entry().places(), hit.level(), chosenCode, places, unclear);

        for (Named v : named) settle(v.same(), "village", chosenCode, places, unclear);

        List<LocationSearchResultDto> exact = places.stream()
                .filter(p -> places.stream().noneMatch(q -> q != p && q.code().startsWith(p.code()))).limit(MAX_PLACES).toList();
        return new Found(exact, unclear.stream().distinct().toList(), text.toString().replace('\u0001', ' '));
    }

    private static void hide(StringBuilder text, int start, int end) {
        for (int i = start; i < end; i++) text.setCharAt(i, '\u0001');
    }

    private static boolean wholeWord(String text, int start, int end) {
        return !(start > 0 && isWord(text.charAt(start - 1)) || end < text.length() && isWord(text.charAt(end)));
    }

    /** "Kokir, Kandal" or "Kokir Kandal": the province that follows has a place with this name. */
    private boolean beforeItsProvince(String text, Entry e, int end) {
        int next = text.startsWith(", ", end) ? end + 2 : text.startsWith(" ", end) ? end + 1 : text.length();
        if (e.khmer() || next >= text.length()) return false;
        return provinceNames.entrySet().stream().anyMatch(p -> text.startsWith(p.getKey(), next) && wholeWord(text, next, next + p.getKey().length())
                && e.places().stream().anyMatch(place -> place.code().length() > 2 && place.code().startsWith(p.getValue())));
    }

    /** The level word next to the name, "" when there is none, or null when this is probably not a place at all. */
    private static String accepted(CharSequence all, Entry e, int start) {
        String text = all.toString();
        int end = start + e.key().length();
        String before = text.substring(0, start).stripTrailing();
        boolean province = isProvince(e.places());
        if (e.khmer()) {
            if (start > 0 && text.charAt(start - 1) == '\u17D2') return null;
            if (end < text.length() && text.charAt(end) >= '\u17B6' && text.charAt(end) <= '\u17D3') return null;
            for (String word : List.of("ទីក្រុង", "ក្រុង", "ឃុំ", "សង្កាត់", "ស្រុក", "ខណ្ឌ", "ខេត្ត", "រាជធានី")) {
                if (before.endsWith(word)) return LEVELS.get(word);
            }
            if (e.key().equals("កណ្ដាល")) return null; // also "middle" and "half"
            if (province) return "";
            boolean everyday = EVERYDAY_KH.stream().anyMatch(e.key()::startsWith);
            boolean there = BEFORE_KH.stream().anyMatch(before::endsWith);
            return e.key().length() >= (everyday ? there ? 7 : 9 : there ? 5 : 7) ? "" : null;
        }
        if (!wholeWord(text, start, end)) return null;
        String previous = before.substring(before.lastIndexOf(' ') + 1);
        String next = text.substring(end).stripLeading().split("[^\\p{L}]", 2)[0];
        String level = LEVELS.containsKey(next) ? LEVELS.get(next) : LEVELS.get(previous);
        if (level != null) return level;
        if (province || e.key().contains(" ") && e.key().length() >= 7 || BEFORE_EN.contains(previous)) return "";
        return null;
    }

    /**
     * "in Ou Trav" is not about the commune Ou, because a capital letter after a single word shows that the name goes on.
     * Small letters show nothing, so there a single word needs a common word after it. A missed name is asked about, a wrong
     * one is not noticed.
     */
    private static boolean partOfALongerName(String cased, String text, Entry e, int start) {
        int next = start + e.key().length() + 1;
        if (e.khmer() || e.key().contains(" ") || isProvince(e.places())
                || next >= text.length() || text.charAt(next - 1) != ' ' || !isWord(text.charAt(next))) return false;
        if (COMMON.contains(text.substring(next).split("[^\\p{L}]", 2)[0])) return false;
        return cased.length() != text.length() || Character.isUpperCase(cased.charAt(next)) || !Character.isUpperCase(cased.charAt(start));
    }

    /** Chooses between places that share a name, or adds them all to {@code unclear}. */
    private static void settle(List<LocationSearchResultDto> same, String level, String chosenCode,
                               List<LocationSearchResultDto> places, List<LocationSearchResultDto> unclear) {
        List<LocationSearchResultDto> left = narrow(same, same.stream().filter(p -> p.level().equals(level)).toList());
        // The smallest named area decides: "Takeo, Samraong district" means inside that district.
        int area = left.stream().mapToInt(p -> areaAround(p, places)).max().orElse(0);
        left = left.stream().filter(p -> areaAround(p, places) == area).toList();
        if (left.size() > 1 && chosenCode != null) {
            left = narrow(left, left.stream().filter(p -> chosenCode.startsWith(p.code()) || p.code().startsWith(chosenCode)).toList());
        }
        if (left.size() > 1) {
            int broadest = left.stream().mapToInt(p -> p.code().length()).min().orElse(0);
            var top = left.stream().filter(p -> p.code().length() == broadest).toList();
            if (top.size() == 1) left = top;
        }
        // Memut district has eight communes called Kokir. Nobody can choose between those, and their weather is the same.
        var areas = new HashSet<String>();
        left = left.stream().filter(p -> p.code().length() < 6 || areas.add(p.code().substring(0, p.code().length() - 2))).toList();
        if (left.size() > 1) unclear.addAll(left);
        else if (!places.contains(left.getFirst())) places.add(left.getFirst());
    }

    /** The length of the longest code in {@code places} that contains this place, or 0. */
    private static int areaAround(LocationSearchResultDto place, List<LocationSearchResultDto> places) {
        return places.stream().map(LocationSearchResultDto::code).filter(c -> !c.equals(place.code()) && place.code().startsWith(c))
                .mapToInt(String::length).max().orElse(0);
    }

    private static List<LocationSearchResultDto> narrow(List<LocationSearchResultDto> before, List<LocationSearchResultDto> after) {
        return after.isEmpty() ? before : after;
    }

    /** The longest village name after ភូមិ, and before or after "village" or "phum". */
    private List<Named> villagesIn(String text, String cased) {
        List<Named> found = new ArrayList<>();
        for (int at = text.indexOf(VILLAGE_KH); at >= 0; at = text.indexOf(VILLAGE_KH, at + 1)) {
            int from = at + VILLAGE_KH.length();
            if (from < text.length() && text.charAt(from) == ' ') from++;
            for (int end = Math.min(from + 40, text.length()); end > from; end--) {
                if (cutsAWord(text, end)) continue;
                // Two letters are too easily the start of another word, unless the word ends there.
                boolean whole = end >= from + 3 || end == from + 2 && (end == text.length() || !isKhmer(text.charAt(end)));
                var same = whole ? villages.get(text.substring(from, end)) : null;
                if (same == null) same = villages.get(text.substring(at, end)); // "Village 1" is a name too
                if (same == null) continue;
                found.add(new Named(from, end, same));
                break;
            }
        }
        List<int[]> words = WORD.matcher(text).results().map(m -> new int[]{m.start(), m.end()}).toList();
        for (int i = 0; i < words.size(); i++) {
            String marker = part(text, words, i, i);
            if (!marker.equals("village") && !marker.equals("phum")) continue;
            int after = i + 1 < words.size() && part(text, words, i + 1, i + 1).equals("of") ? i + 2 : i + 1;
            Named longest = null;
            for (int n = 1; n <= MAX_VILLAGE_WORDS; n++) {
                for (int first : new int[]{i - n, after}) {
                    int last = first + n - 1;
                    if (first < 0 || last >= words.size() || !joined(text, words, Math.min(first, i), Math.max(last, i))) continue;
                    String name = part(text, words, first, last);
                    var same = name.length() < 2 || COMMON.contains(name) || provinceNames.containsKey(name) ? null : villages.get(name);
                    boolean whole = first < i ? endsHere(text, cased, words, first, first - 1) : endsHere(text, cased, words, last, last + 1);
                    if (same != null && whole) longest = new Named(words.get(first)[0], words.get(last)[1], same);
                }
            }
            if (longest != null) found.add(longest);
        }
        return found;
    }

    /** Whether a cut here would split a Khmer letter from its vowel, or a number. */
    private static boolean cutsAWord(String text, int end) {
        char last = text.charAt(end - 1);
        if (last == '\u17D2' || end == text.length()) return last == '\u17D2';
        char next = text.charAt(end);
        return next >= '\u17B6' && next <= '\u17D3' || Character.isDigit(last) && Character.isDigit(next);
    }

    /** Whether the name stops at this word. "Chen" is not the name in "Samrong Chen village", because "Samrong" belongs to it. */
    private static boolean endsHere(String text, String cased, List<int[]> words, int name, int next) {
        if (next < 0 || next >= words.size() || !joined(text, words, Math.min(name, next), Math.max(name, next))) return true;
        if (COMMON.contains(part(text, words, next, next))) return true;
        return cased.length() == text.length()
                && Character.isUpperCase(cased.charAt(words.get(name)[0])) && !Character.isUpperCase(cased.charAt(words.get(next)[0]));
    }

    /** Whether only single spaces separate these words. A comma ends a name. */
    private static boolean joined(String text, List<int[]> words, int first, int last) {
        for (int i = first; i < last; i++) {
            if (words.get(i)[1] + 1 != words.get(i + 1)[0] || text.charAt(words.get(i)[1]) != ' ') return false;
        }
        return true;
    }

    private static String part(String text, List<int[]> words, int first, int last) {
        return text.substring(words.get(first)[0], words.get(last)[1]);
    }

    /** One spelling for text and names: small letters, no apostrophes or hidden spaces, 0-9 digits, one form of ណ្ដ. */
    static String normalize(String s) {
        return tidy(s == null ? "" : s.toLowerCase(Locale.ROOT)).replace("kompong", "kampong");
    }

    private static String tidy(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            if (c == '\'' || c == '\u2019' || c == '\u2018' || c == '\u200B' || c == '\u200C' || c == '"') continue;
            out.append(c >= '\u17E0' && c <= '\u17E9' ? (char) ('0' + c - '\u17E0') : c == '-' || Character.isWhitespace(c) ? ' ' : c);
        }
        return out.toString().replace("ណ្ត", "ណ្ដ").replaceAll(" +", " ").replaceAll("(ទី|ភូមិ) (?=\\d)", "$1").trim();
    }

    private static boolean isWord(char c) {
        return Character.isLetterOrDigit(c) && !isKhmer(c);
    }

    private static boolean isKhmer(char c) {
        return c >= '\u1780' && c <= '\u17FF';
    }
}
