package rupp.co.weather.features.ai.service;

import rupp.co.weather.features.location.dto.LocationSearchResultDto;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Finds the provinces, districts, communes and villages named in a question.
 * Several hundred communes share a name, and many Khmer names are also ordinary words ("new", "field", "mango"). So a
 * short or ordinary name only counts next to a word such as ឃុំ or "commune", and a shared name is never guessed.
 */
final class PlaceNames {

    static final int MAX_PLACES = 3;
    private static final int MAX_CHOICES = 6;

    /** {@code unclear} holds places that share the name in the question; {@code rest} is the question without place names. */
    record Found(List<LocationSearchResultDto> places, List<LocationSearchResultDto> unclear, String rest) {}

    private record Entry(String key, boolean khmer, List<LocationSearchResultDto> places) {}

    private record Hit(Entry entry, int start, String level) {}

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
    private static final Set<String> NOT_A_VILLAGE = Set.of("my", "the", "our", "this", "a", "in", "every", "your", "their", "of", "and", "is", "near", "at");

    private final List<Entry> entries;

    PlaceNames(Collection<LocationSearchResultDto> all) {
        Map<String, List<LocationSearchResultDto>> byName = new LinkedHashMap<>();
        Map<String, LocationSearchResultDto> byCode = new HashMap<>();
        for (LocationSearchResultDto p : all) {
            byCode.put(p.code(), p);
            add(byName, normalize(p.nameEn()), p);
            add(byName, normalize(p.nameKh()).replaceFirst("^(រាជធានី|ខេត្ត)", ""), p);
        }
        ALIASES.forEach((name, code) -> add(byName, normalize(name), byCode.get(code)));
        entries = byName.entrySet().stream()
                .map(e -> new Entry(e.getKey(), isKhmer(e.getKey().charAt(0)), e.getValue()))
                .sorted(Comparator.comparingInt((Entry e) -> e.key().length()).reversed()).toList();
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    private static void add(Map<String, List<LocationSearchResultDto>> byName, String key, LocationSearchResultDto place) {
        if (place == null || key.length() < 2) return;
        var same = byName.computeIfAbsent(key, k -> new ArrayList<>());
        if (!same.contains(place)) same.add(place);
    }

    /**
     * @param chosenCode    the place selected on the page; it decides only between places that share a name
     * @param villagesNamed looks up villages by possible exact names, already normalised; asked only after the word "village"
     */
    Found find(String question, String chosenCode, Function<List<String>, List<LocationSearchResultDto>> villagesNamed) {
        String cased = tidy(question);
        StringBuilder text = new StringBuilder(normalize(question));
        List<Hit> hits = new ArrayList<>();
        for (Entry e : entries) {
            for (int at = text.indexOf(e.key()); at >= 0; at = text.indexOf(e.key(), at + 1)) {
                String level = accepted(text, e, at);
                if (level == null || level.isEmpty() && partOfALongerName(cased, text.length(), e, at)) continue;
                hits.add(new Hit(e, at, level));
                for (int i = 0; i < e.key().length(); i++) text.setCharAt(at + i, '\u0001');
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

        var villages = villagesNamed.apply(villageNames(text.toString()));
        if (!villages.isEmpty()) {
            int longest = villages.stream().mapToInt(v -> normalize(v.nameKh()).length()).max().orElse(0);
            boolean khmer = text.indexOf("ភូមិ") >= 0;
            var best = khmer ? villages.stream().filter(v -> normalize(v.nameKh()).length() == longest).toList() : villages;
            // "New village" exists hundreds of times. Without a commune or district it says nothing, so it is left alone.
            settle(best, "village", chosenCode, places, new ArrayList<>());
        }

        List<LocationSearchResultDto> exact = places.stream()
                .filter(p -> places.stream().noneMatch(q -> q != p && q.code().startsWith(p.code()))).limit(MAX_PLACES).toList();
        return new Found(exact, unclear.stream().distinct().limit(MAX_CHOICES).toList(), text.toString().replace('\u0001', ' '));
    }

    /** The level word next to the name, "" when there is none, or null when this is probably not a place at all. */
    private static String accepted(CharSequence all, Entry e, int start) {
        String text = all.toString();
        int end = start + e.key().length();
        String before = text.substring(0, start).stripTrailing();
        boolean province = e.places().stream().anyMatch(p -> p.level().equals("province"));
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
        if (start > 0 && isWord(text.charAt(start - 1)) || end < text.length() && isWord(text.charAt(end))) return null;
        String previous = before.substring(before.lastIndexOf(' ') + 1);
        String next = text.substring(end).stripLeading().split("[^\\p{L}]", 2)[0];
        String level = LEVELS.containsKey(next) ? LEVELS.get(next) : LEVELS.get(previous);
        if (level != null) return level;
        if (province || e.key().contains(" ") && e.key().length() >= 7 || BEFORE_EN.contains(previous)) return "";
        return null;
    }

    /** "in Ou Ta Ki" is not about the commune Ou: a single short name followed by another capital letter goes on. */
    private static boolean partOfALongerName(String cased, int length, Entry e, int start) {
        int next = start + e.key().length() + 1;
        return !e.khmer() && !e.key().contains(" ") && cased.length() == length && next < length
                && cased.charAt(next - 1) == ' ' && Character.isUpperCase(cased.charAt(next))
                && e.places().stream().noneMatch(p -> p.level().equals("province"));
    }

    /** Chooses between places that share a name, or adds them all to {@code unclear}. */
    private static void settle(List<LocationSearchResultDto> same, String level, String chosenCode,
                               List<LocationSearchResultDto> places, List<LocationSearchResultDto> unclear) {
        List<LocationSearchResultDto> left = narrow(same, same.stream().filter(p -> p.level().equals(level)).toList());
        left = narrow(left, left.stream().filter(p -> places.stream().anyMatch(q -> !q.code().equals(p.code()) && p.code().startsWith(q.code()))).toList());
        if (left.size() > 1 && chosenCode != null) {
            left = narrow(left, left.stream().filter(p -> chosenCode.startsWith(p.code()) || p.code().startsWith(chosenCode)).toList());
        }
        if (left.size() > 1) {
            int broadest = left.stream().mapToInt(p -> p.code().length()).min().orElse(0);
            var top = left.stream().filter(p -> p.code().length() == broadest).toList();
            if (top.size() == 1) left = top;
        }
        // Memut district has eight communes called Kokir. Nobody can choose between those, and their weather is the same.
        var districts = new java.util.HashSet<String>();
        left = left.stream().filter(p -> p.code().length() != 6 || districts.add(p.code().substring(0, 4))).toList();
        if (left.size() > 1) unclear.addAll(left);
        else if (!places.contains(left.getFirst())) places.add(left.getFirst());
    }

    private static List<LocationSearchResultDto> narrow(List<LocationSearchResultDto> before, List<LocationSearchResultDto> after) {
        return after.isEmpty() ? before : after;
    }

    private static List<String> villageNames(String text) {
        List<String> names = new ArrayList<>();
        int kh = text.indexOf("ភូមិ");
        if (kh >= 0) {
            String after = text.substring(kh + 4).stripLeading();
            for (int n = Math.min(30, after.length()); n >= 3; n--) {
                boolean cut = n < after.length() && after.charAt(n) >= '\u17B6' && after.charAt(n) <= '\u17D3' || after.charAt(n - 1) == '\u17D2';
                if (!cut && after.charAt(n - 1) != ' ') names.add(after.substring(0, n));
            }
            return names;
        }
        String[] words = text.split("[^\\p{L}\u0001]+");
        for (int i = 0; i < words.length; i++) {
            if (!words[i].equals("village") && !words[i].equals("phum")) continue;
            for (int n = 3; n >= 1; n--) {
                if (i + n < words.length) names.add(String.join(" ", List.of(words).subList(i + 1, i + 1 + n)));
                if (i - n >= 0) names.add(String.join(" ", List.of(words).subList(i - n, i)));
            }
        }
        names.removeIf(n -> n.length() < 3 || n.indexOf('\u0001') >= 0 || List.of(n.split(" ")).stream().anyMatch(NOT_A_VILLAGE::contains));
        return names;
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
        return out.toString().replace("ណ្ត", "ណ្ដ").replaceAll(" +", " ").replaceAll("ទី (?=\\d)", "ទី").trim();
    }

    private static boolean isWord(char c) {
        return Character.isLetterOrDigit(c) && !isKhmer(c);
    }

    private static boolean isKhmer(char c) {
        return c >= '\u1780' && c <= '\u17FF';
    }
}
