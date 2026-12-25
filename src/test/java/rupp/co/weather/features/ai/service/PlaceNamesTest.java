package rupp.co.weather.features.ai.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import rupp.co.weather.features.location.dto.LocationSearchResultDto;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** Uses the real public list of provinces, districts and communes, because shared and ordinary names are the difficulty. */
class PlaceNamesTest {
    private static final List<LocationSearchResultDto> ALL = load();
    private static final PlaceNames NAMES = new PlaceNames(ALL);
    private static final Function<List<String>, List<LocationSearchResultDto>> NO_VILLAGES = names -> List.of();

    private static List<LocationSearchResultDto> load() {
        try (var in = new java.io.BufferedReader(new InputStreamReader(PlaceNamesTest.class.getResourceAsStream("/cambodia-places.tsv"), StandardCharsets.UTF_8))) {
            return in.lines().map(l -> l.split("\t")).map(c -> new LocationSearchResultDto(c[0], c[1], c[1].substring(0, 2), c[3], c[2], 0., 0.)).toList();
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private static String codes(String question, String chosen) {
        return NAMES.find(question, chosen, NO_VILLAGES).places().stream().map(LocationSearchResultDto::code).collect(Collectors.joining(" "));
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
        var found = NAMES.find(question, "120404", NO_VILLAGES);
        assertEquals(List.of(), found.places());
        assertEquals(List.of(), found.unclear());
    }

    @Test void aSharedNameIsAskedAboutUnlessTheQuestionOrThePageDecides() {
        var shared = NAMES.find("Will it rain in Kokir?", "120404", NO_VILLAGES);
        assertEquals(List.of(), shared.places());
        assertTrue(shared.unclear().size() > 1 && shared.unclear().size() <= 6);
        assertTrue(shared.unclear().stream().allMatch(p -> p.nameEn().equals("Kokir")));

        var takeo = NAMES.find("Samraong commune in Takeo: should I spray?", "120404", NO_VILLAGES);
        assertTrue(takeo.unclear().size() > 1 && takeo.unclear().stream().allMatch(p -> p.level().equals("commune") && p.provinceCode().equals("21")));

        LocationSearchResultDto one = ALL.stream().filter(p -> p.nameEn().equals("Kokir")).findFirst().orElseThrow();
        assertEquals(one.code(), codes("Will it rain in Kokir?", one.code()));
    }

    @Test void aReplyWithTheProvinceSettlesASharedName() {
        assertEquals("080206", codes(AiAdvisorService.joinReply("Will it rain in Kokir?", "Kandal"), "120404"));
        assertEquals("250314", codes(AiAdvisorService.joinReply("Will it rain in Kokir?", "Memut"), "120404"), "eight communes there share the name");
        assertEquals("Will it rain\nin Kokir?", AiAdvisorService.lastUserMessage("User: Hello\nAssistant: Hi\nUser: Will it rain\nin Kokir?\nAssistant: Which one?"));
        assertNull(AiAdvisorService.lastUserMessage("Assistant: Hi"));
        assertNull(AiAdvisorService.lastUserMessage(null));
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
            var found = NAMES.find("Weather in " + p.nameEn() + " " + p.level() + ", " + province + " province?", null, NO_VILLAGES);
            boolean direct = found.places().stream().anyMatch(q -> q.code().equals(p.code())
                    || q.nameEn().equals(p.nameEn()) && q.code().length() == 6 && q.code().substring(0, 4).equals(p.code().substring(0, 4)));
            boolean offered = found.unclear().stream().anyMatch(q -> q.nameEn().equalsIgnoreCase(p.nameEn()));
            assertTrue(direct || offered, p.code() + " " + p.nameEn() + " -> " + found.places());
            if (!direct) asked++;
        }
        System.out.println("places that need a question back: " + asked);
        assertTrue(asked < 60, "needed a question back: " + asked);
    }

    @Test void villagesNeedTheWordVillageAndOneClearMatch() {
        var a = new LocationSearchResultDto("village", "02010101", "02", "អូរតាញា", "Ou Ta Nhea", 0., 0.);
        var b = new LocationSearchResultDto("village", "17010101", "17", "អូរតាញា", "Ou Ta Nhea", 0., 0.);
        Function<List<String>, List<LocationSearchResultDto>> both = names -> names.contains("ou ta nhea") || names.contains("អូរតាញា") ? List.of(a, b) : List.of();
        assertEquals(List.of(a), NAMES.find("Rain in Ou Ta Nhea village, Battambang?", "120404", both).places());
        assertEquals(List.of(b), NAMES.find("ភូមិអូរតាញា ខេត្តសៀមរាប មានភ្លៀងទេ", "120404", both).places());
        assertEquals(List.of(), NAMES.find("Rain in Ou Ta Nhea village?", "120404", both).places());
        assertEquals(List.of(), NAMES.find("Rain near Ou Ta Nhea?", "120404", names -> { assertEquals(List.of(), names); return List.of(); }).places());
    }

    @Test void theAnswerLanguageFollowsTheQuestion() {
        assertFalse(AiAdvisorService.answersInKhmer("I am a farmer in Battambang"));
        assertFalse(AiAdvisorService.answersInKhmer("What is the best time to plant ស្រូវ this month?"));
        assertTrue(AiAdvisorService.answersInKhmer("តើថ្ងៃនេះមាន UV ខ្ពស់ទេ?"));
        assertTrue(AiAdvisorService.answersInKhmer("Will it rain today? Please answer in Khmer"));
        assertFalse(AiAdvisorService.answersInKhmer("តើថ្ងៃនេះមានភ្លៀងទេ? សូមឆ្លើយជាភាសាអង់គ្លេស"));
    }
}
