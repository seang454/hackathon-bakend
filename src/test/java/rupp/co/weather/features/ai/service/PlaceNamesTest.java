package rupp.co.weather.features.ai.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import rupp.co.weather.features.location.dto.LocationSearchResultDto;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** Uses the real public list of provinces, districts and communes, because shared and ordinary names are the difficulty. */
class PlaceNamesTest {
    private static final List<LocationSearchResultDto> ALL = load();
    private static final PlaceNames NAMES = new PlaceNames(ALL);

    private static List<LocationSearchResultDto> load() {
        try (var in = new java.io.BufferedReader(new InputStreamReader(PlaceNamesTest.class.getResourceAsStream("/cambodia-places.tsv"), StandardCharsets.UTF_8))) {
            return in.lines().map(l -> l.split("\t")).map(c -> new LocationSearchResultDto(c[0], c[1], c[1].substring(0, 2), c[3], c[2], 0., 0.)).toList();
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private static String codes(String question, String chosen) {
        return NAMES.find(question, chosen).places().stream().map(LocationSearchResultDto::code).collect(Collectors.joining(" "));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "I am a farmer in Battambang province and I grow rice|02",
            "Will it rain in Siem Reap tomorrow?|17",
            "weather sihanoukville|18",
            "Is it hot in Kep?|23",
            "Compare Battambang and Siem Reap|02 17",
            "Rain in Kompong Cham?|03",
            "Is it windy in Poipet?|0110",
            "Tuol Kork air quality|1204",
            "Weather in Tonle Basak, Phnom Penh|120101",
            "Weather in Kokir Kandal|080206",
            "will it rain in kokir kandal tomorrow|080206",
            "Kokir, Kandal|080206",
            "Is it hot in Kokir Battambang?|02",
            "Tuek L'ak Ti Muoy forecast|120404",
            "តើខេត្តបាត់ដំបងមានភ្លៀងទេ?|02",
            "អាកាសធាតុនៅសៀមរាបថ្ងៃស្អែក|17",
            "ខ្ញុំនៅសង្កាត់ទន្លេបាសាក់ រាជធានីភ្នំពេញ|120101",
            "ស្រុកព្រៃនប់មានខ្យល់ខ្លាំងទេ|1802",
            "សង្កាត់ទឹកល្អក់ទី១ ក្តៅទេ|120404",
            "ខេត្តកណ្តាលមានភ្លៀងទេ|08"})
    void findsThePlaceInTheQuestion(String question, String expected) {
        String found = codes(question, "120404");
        assertEquals(expected, found);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Should I water my rice field now or wait for rain?|x",
            "What is the price of new mango trees?|x",
            "ស្លឹកស្រូវរបស់ខ្ញុំលឿង តើខ្ញុំគួរពិនិត្យអ្វី?|x",
            "ខ្ញុំដាំស្វាយនៅវាលក្បែរផ្សារ តើគួរស្រោចទឹកថ្លាទេ?|x",
            "ថ្មី ចេក ដូង ពពក|x",
            "ពាក់កណ្តាលខែនេះមានភ្លៀងទេ|x",
            "ដីឥដ្ឋល្អសម្រាប់ដាំអ្វី|x"})
    void ordinaryWordsAreNotPlaces(String question, String ignored) {
        var found = NAMES.find(question, "120404");
        assertEquals(List.of(), found.places());
        assertEquals(List.of(), found.unclear());
    }

    @Test void aSharedNameIsAskedAboutUnlessTheQuestionOrThePageDecides() {
        var shared = NAMES.find("Will it rain in Kokir?", "120404");
        assertEquals(List.of(), shared.places());
        assertEquals(3, shared.unclear().size(), "one for each district");
        assertTrue(shared.unclear().stream().allMatch(p -> p.nameEn().equals("Kokir")));

        var takeo = NAMES.find("Samraong commune in Takeo: should I spray?", "120404");
        assertTrue(takeo.unclear().size() > 1 && takeo.unclear().stream().allMatch(p -> p.level().equals("commune") && p.provinceCode().equals("21")));

        LocationSearchResultDto one = ALL.stream().filter(p -> p.nameEn().equals("Kokir")).findFirst().orElseThrow();
        assertEquals(one.code(), codes("Will it rain in Kokir?", one.code()));
    }

    @Test void aReplyWithTheProvinceSettlesASharedName() {
        assertEquals("080206", codes(AiAdvisorService.joinReply("Will it rain in Kokir?", "Kandal"), "120404"));
        assertEquals("250314", codes(AiAdvisorService.joinReply("Will it rain in Kokir?", "Memut"), "120404"), "eight communes there share the name");
        assertEquals(List.of("Will it rain\nin Kokir?", "Hello"), AiAdvisorService.lastUserMessages("User: Hello\nAssistant: Hi\nUser: Will it rain\nin Kokir?\nAssistant: Which one?"));
        assertEquals(List.of(), AiAdvisorService.lastUserMessages("Assistant: Hi"));
        assertEquals(List.of(), AiAdvisorService.lastUserMessages(null));
    }

    @Test void everyProvinceIsFoundInBothLanguages() {
        for (var p : ALL) {
            if (!p.level().equals("province")) continue;
            assertEquals(p.code(), codes("Weather in " + p.nameEn() + " today?", null), p.nameEn());
            assertEquals(p.code(), codes("អាកាសធាតុខេត្ត" + p.nameKh().replace("រាជធានី", "") + "ថ្ងៃនេះ", null), p.nameEn());
        }
    }

    @Test void everyDistrictAndCommuneIsFoundWithItsLevelAndProvince() {
        int asked = 0;
        for (var p : ALL) {
            if (p.level().equals("province")) continue;
            String province = ALL.stream().filter(q -> q.code().equals(p.provinceCode())).findFirst().orElseThrow().nameEn();
            var found = NAMES.find("Weather in " + p.nameEn() + " " + p.level() + ", " + province + " province?", null);
            boolean direct = found.places().stream().anyMatch(q -> q.code().equals(p.code())
                    || q.nameEn().equals(p.nameEn()) && q.code().length() == 6 && q.code().substring(0, 4).equals(p.code().substring(0, 4)));
            boolean offered = found.unclear().stream().anyMatch(q -> q.nameEn().equalsIgnoreCase(p.nameEn()));
            assertTrue(direct || offered, p.code() + " " + p.nameEn() + " -> " + found.places());
            if (!direct) asked++;
        }
        System.out.println("places that need a question back: " + asked);
        assertTrue(asked < 60, "needed a question back: " + asked);
    }

    private static LocationSearchResultDto village(String code, String nameEn, String nameKh) {
        return new LocationSearchResultDto("village", code, code.substring(0, 2), nameKh, nameEn, 0., 0.);
    }

    private static final PlaceNames WITH_VILLAGES = new PlaceNames(Stream.concat(ALL.stream(), Stream.of(
            village("07020304", "Samraong Chen", "សំរោងចិន"), village("03010101", "Chen", "ចិន"), village("14010101", "Chen", "ចិន"),
            village("18020102", "Banteay Prei", "បន្ទាយប្រីយ៍"), village("01020101", "Prei", "ប្រីយ៍"), village("07020305", "Meun Dam", "ម៉ឺនដាំ"),
            village("18020104", "Trapeang S'oy Ti Muoy", "ត្រពាំងស្អុយទី១"), village("10010101", "Kampong Cham", "កំពង់ចាម"),
            village("12010101", "Phum Muoy", "ភូមិ ១"), village("12010110", "Phum Dab", "ភូមិ ១០"), village("12020101", "Phum Muoy", "ភូមិ ១"),
            village("02020302", "Popeal Khae", "ពពាលខែ"), village("02020408", "Popeal Khae", "ពពាលខែ"), village("08020301", "Popeal Khae", "ពពាលខែ"))).toList());

    @ParameterizedTest
    @CsvSource(delimiter = '|', emptyValue = "", nullValues = "none", value = {
            "Will it rain in Samraong Chen village?|07020304|0",
            "will it rain in samraong chen village tomorrow|07020304|0",
            "WILL IT RAIN IN MEUN DAM VILLAGE?|07020305|0",
            "Is Banteay Prei village safe?|18020102|0",
            "weather for the village of Meun Dam|07020305|0",
            "rain in phum meun dam tomorrow|07020305|0",
            "Rain in Trapeang S'oy Ti Muoy village?|18020104|0",
            "តើភូមិត្រពាំងស្អុយទី ១ មានភ្លៀងទេ?|18020104|0",
            "តើភូមិសំរោងចិនមានភ្លៀងទេ?|07020304|0",
            "ភូមិ១ សង្កាត់ទន្លេបាសាក់ ក្តៅទេ|12010101|0",
            "ភូមិ ១០ សង្កាត់ទន្លេបាសាក់ ក្តៅទេ|12010110|0",
            "ភូមិពពាលខែ ឃុំអូរតាគី ស្រុកថ្មគោល ខេត្តបាត់ដំបង មានភ្លៀងទេ|02020302|0",
            // A wrong spelling is never read as the shorter village Chen.
            "Will it rain in Samrong Chen village?|none|0",
            "will it rain in samrong chen village|none|0",
            "Is Chen village hot?|none|2",
            "Rain in Popeal Khae village?|none|3",
            "Rain in Popeal Khae village, Kandal?|08020301|0",
            "Rain in Popeal Khae village, Battambang?|02|2",
            "Is my village in Battambang safe?|02|0",
            "Rain in my village, Kampong Cham?|03|0",
            "Kampong Cham village weather|03|0",
            "Is the village safe?|none|0",
            "will it rain in ou trav|none|0"})
    void findsVillages(String question, String expected, int unclear) {
        var found = WITH_VILLAGES.find(question, "120404");
        assertEquals(expected == null ? "" : expected, found.places().stream().map(LocationSearchResultDto::code).collect(Collectors.joining(" ")));
        assertEquals(unclear, found.unclear().size(), () -> found.unclear().toString());
    }

    /** The village list is not in this repository, so the 1,661 commune names stand in for it. */
    @Test void everyVillageNameIsFoundAndNeverMistakenForAnother() {
        List<LocationSearchResultDto> villages = ALL.stream().filter(p -> p.level().equals("commune")).map(c -> village(c.code() + "01", c.nameEn(), c.nameKh())).toList();
        PlaceNames names = new PlaceNames(Stream.concat(ALL.stream(), villages.stream()).toList());
        List<String> wrong = new java.util.ArrayList<>();
        for (var v : villages) {
            for (String question : List.of("Will it rain in " + v.nameEn() + " village?", "will it rain in " + v.nameEn().toLowerCase() + " village tomorrow",
                    "តើភូមិ" + v.nameKh() + " មានភ្លៀងទេ?")) {
                var found = names.find(question, null);
                if (found.places().stream().anyMatch(p -> p.level().equals("province")) && question.contains("village")) continue; // named like a province
                var all = Stream.concat(found.places().stream(), found.unclear().stream()).toList();
                boolean onlyThisName = all.stream().allMatch(p -> p.level().equals("village") && (same(p.nameEn(), v.nameEn()) || same(p.nameKh(), v.nameKh())));
                if (!all.contains(v) || !onlyThisName) wrong.add(question + " -> " + all.stream().map(p -> p.code() + " " + p.nameEn()).toList());
            }
        }
        assertEquals(List.of(), wrong);
    }

    private static boolean same(String a, String b) {
        return PlaceNames.withoutVillage(PlaceNames.normalize(a)).equals(PlaceNames.withoutVillage(PlaceNames.normalize(b)));
    }

    @Test void theSmallestNamedAreaDecidesBetweenSharedNames() {
        assertEquals("02020302", codes(WITH_VILLAGES, "Popeal Khae village\nin Battambang\nin Ou Ta Ki"));
        assertTrue(NAMES.find("Will it rain in Samraong?", null).unclear().size() > 6, "all of them, not only the first six");
    }

    private static String codes(PlaceNames names, String question) {
        return names.find(question, null).places().stream().map(LocationSearchResultDto::code).collect(Collectors.joining(" "));
    }

    @Test void theAnswerLanguageFollowsTheQuestion() {
        assertFalse(AiAdvisorService.answersInKhmer("I am a farmer in Battambang"));
        assertFalse(AiAdvisorService.answersInKhmer("What is the best time to plant ស្រូវ this month?"));
        assertTrue(AiAdvisorService.answersInKhmer("តើថ្ងៃនេះមាន UV ខ្ពស់ទេ?"));
        assertTrue(AiAdvisorService.answersInKhmer("Will it rain today? Please answer in Khmer"));
        assertFalse(AiAdvisorService.answersInKhmer("តើថ្ងៃនេះមានភ្លៀងទេ? សូមឆ្លើយជាភាសាអង់គ្លេស"));
    }
}
