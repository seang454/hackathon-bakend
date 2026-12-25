package rupp.co.weather.features.alerts.safety;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import rupp.co.weather.features.ai.client.GeminiClient;
import rupp.co.weather.features.alerts.domain.WeatherAlert;
import rupp.co.weather.features.alerts.safety.AlertEvidence.*;
import rupp.co.weather.features.alerts.safety.AlertMessageRenderer.Content;
import rupp.co.weather.features.alerts.safety.AlertMessageRenderer.CropName;
import rupp.co.weather.features.alerts.service.AlertContentAnalyzer;
import rupp.co.weather.features.location.dto.LocationSearchResultDto;
import rupp.co.weather.features.location.dto.ProvinceDto;
import rupp.co.weather.features.location.service.LocationService;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static rupp.co.weather.features.alerts.safety.Fixtures.*;

class AlertContentTest {
    private final LocationService places = mock(LocationService.class);
    private final AlertMessageRenderer renderer = new AlertMessageRenderer();
    private final AlertAiGuardrail guardrail = new AlertAiGuardrail(new AlertLocationResolver(places));
    private final OffsetDateTime noon = at(12);
    private final AlertEvidence spray = evidence("AGRI_SPRAY", 80, "%", 60, AlertSeverity.ADVISORY, noon).toBuilder()
            .kind(Kind.FORECAST).primary(new Reading("RAIN_PROBABILITY_PCT", 80., "%", 60))
            .supporting(List.of(new Reading("WIND_KPH", 12., "km/h", 0))).build();
    private final Content facts = renderer.content(spray, AlertType.PERSONAL_ADVISORY, null, new CropName("Rice", "ស្រូវ"));

    @BeforeEach void setUp() {
        when(places.getAllProvinces()).thenReturn(List.of(
                new ProvinceDto("12", "ភ្នំពេញ", "Phnom Penh", "", 0., 0., ""), new ProvinceDto("02", "បាត់ដំបង", "Battambang", "", 0., 0., "")));
    }

    private Optional<String> withEnglishAdvice(String text) {
        return guardrail.reject(new Content(facts.happeningKh(), facts.happeningEn(), facts.impactKh(), facts.impactEn(), facts.solutionKh(), text), facts, spray);
    }

    private Optional<String> withKhmerAdvice(String text) {
        return guardrail.reject(new Content(facts.happeningKh(), facts.happeningEn(), facts.impactKh(), facts.impactEn(), text, facts.solutionEn()), facts, spray);
    }

    @Test void deterministicTextPassesItsOwnGuardrail() {
        assertEquals(Optional.empty(), guardrail.reject(facts, facts, spray));
    }

    // 19, 20, 21
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Wait until the wind is below 9 km/h.|unsupported_number",
            "Rain chance is 80 mm, so wait.|unsupported_unit",
            "Farmers in Battambang should wait.|wrong_location",
            "Farmers near Takhmao should wait.|wrong_location",
            "This is a HIGH alert, so wait.|wrong_severity",
            "This is an emergency, so stop.|exaggerated",
            "We measured strong wind, so wait.|estimate_called_observation",
            "MOWRAM says you should wait.|unsupported_claim",
            "Please evacuate your field.|unsupported_claim",
            "Apply fungicide after the rain.|unsupported_claim"})
    void inventedEnglishIsRejected(String text, String reason) {
        assertEquals(Optional.of(reason), withEnglishAdvice(text));
    }

    // 19, 22
    @Test void khmerDigitsAreReadAsNumbers() {
        assertEquals("80.5", AlertAiGuardrail.normalizeDigits("៨០.៥"));
        assertEquals(Optional.of("unsupported_number"), withKhmerAdvice("សូមរង់ចាំ ៩៩ នាទី។"));
        String khmerDigits = facts.happeningKh().replace("80", "៨០");
        assertNotEquals(facts.happeningKh(), khmerDigits);
        assertEquals(Optional.empty(), guardrail.reject(new Content(khmerDigits, facts.happeningEn(), facts.impactKh(), facts.impactEn(),
                facts.solutionKh(), facts.solutionEn()), facts, spray));
        assertEquals(Optional.of("languages_disagree"), withKhmerAdvice("ឱកាសភ្លៀង ៨០% សូមរង់ចាំ។"));
    }

    @Test void inventedKhmerIsRejected() {
        assertEquals(Optional.of("wrong_location"), withKhmerAdvice("កសិករនៅបាត់ដំបងសូមរង់ចាំ។"));
        assertEquals(Optional.of("unsupported_claim"), withKhmerAdvice("សូមជម្លៀសចេញពីស្រែ។"));
        assertEquals(Optional.of("unsupported_claim"), withKhmerAdvice("ក្រសួងបានប្រកាសឱ្យរង់ចាំ។"));
        assertEquals(Optional.of("exaggerated"), withKhmerAdvice("ស្ថានភាពអាសន្ន សូមរង់ចាំ។"));
        assertEquals(Optional.of("bad_khmer_field"), withKhmerAdvice("Please wait."));
        assertEquals(Optional.of("bad_english_field"), withEnglishAdvice(null));
    }

    @Test void rejectedOrUnavailableAiFallsBackToTheSameFacts() {
        var gemini = mock(GeminiClient.class);
        var properties = new AlertSafetyProperties();
        var analyzer = new AlertContentAnalyzer(gemini, JSON, renderer, guardrail, properties);
        when(gemini.isConfigured()).thenReturn(true);
        var crop = new CropName("Rice", "ស្រូវ");
        analyzer.analyze(spray, AlertType.PERSONAL_ADVISORY, null, crop, true);
        verify(gemini, never()).generateAnswer(any(), any());

        properties.setAiContentEnabled(true);
        var good = new Content("ignored", "ignored", facts.impactKh(), "Drift can waste your spray.", facts.solutionKh(), facts.solutionEn());
        when(gemini.generateAnswer(any(), any()))
                .thenReturn(JSON.writeValueAsString(new Content(facts.happeningKh(), facts.happeningEn(), facts.impactKh(),
                        "Yield falls 40%.", facts.solutionKh(), facts.solutionEn())))
                .thenReturn("not json").thenThrow(new IllegalStateException("quota"))
                .thenReturn(JSON.writeValueAsString(new Content(facts.happeningKh(), facts.happeningEn(), good.impactKh(),
                        good.impactEn(), good.solutionKh(), good.solutionEn())));
        for (int i = 0; i < 3; i++) {
            var fallback = analyzer.analyze(spray, AlertType.PERSONAL_ADVISORY, null, crop, true);
            assertFalse(fallback.aiAnalyzed());
            assertEquals(facts, fallback.content());
        }
        var accepted = analyzer.analyze(spray, AlertType.PERSONAL_ADVISORY, null, crop, true);
        assertTrue(accepted.aiAnalyzed());
        assertEquals(facts.happeningEn(), accepted.content().happeningEn());
        assertFalse(analyzer.analyze(rain(38.5, AlertSeverity.HIGH, noon), AlertType.PUBLIC_HAZARD, 35., null, true).aiAnalyzed());
        verify(gemini, times(4)).generateAnswer(any(), any());
    }

    private static final String GOOD_EN = "The heat can make you tired faster than usual. Drink water often and rest in the shade.";
    private static final String GOOD_KH = "កម្ដៅអាចធ្វើឱ្យអ្នកឆាប់អស់កម្លាំង។ សូមផឹកទឹកញឹកញាប់ និងសម្រាកក្នុងម្លប់។";
    private final AlertEvidence heat = evidence("TEMP_C", 40.5, "°C", 0, AlertSeverity.HIGH, noon);
    private final WeatherAlert hot = alert(heat, AlertType.PUBLIC_HAZARD, renderer.content(heat, AlertType.PUBLIC_HAZARD, 40., null));

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "It is 40 degrees outside.|unsupported_number",
            "Drink ២ bottles of water.|unsupported_number",
            "People in Battambang should rest.|wrong_location",
            "Farmers near Takhmao should rest.|wrong_location",
            "This is a HIGH alert.|wrong_severity",
            "This heat is deadly.|exaggerated",
            "We measured strong heat.|estimate_called_observation",
            "MOWRAM asks you to rest.|unsupported_claim",
            "It will get cooler tomorrow.|unsupported_claim",
            "The rain will stop later.|unsupported_claim",
            "Take paracetamol and rest.|unsupported_claim",
            "Working in the field is safe.|unsupported_claim",
            "Read more at https://example.test now.|markup"})
    void anExplanationMayNotAddFacts(String text, String reason) {
        assertEquals(Optional.of(reason), guardrail.rejectExplanation(text, GOOD_KH, hot));
    }

    @Test void theKhmerExplanationIsCheckedToo() {
        assertEquals(Optional.empty(), guardrail.rejectExplanation(GOOD_EN, GOOD_KH, hot));
        assertEquals(Optional.of("unsupported_number"), guardrail.rejectExplanation(GOOD_EN, "សីតុណ្ហភាព ៤០ អង្សា។", hot));
        assertEquals(Optional.of("wrong_location"), guardrail.rejectExplanation(GOOD_EN, "អ្នកនៅបាត់ដំបងសូមសម្រាក។", hot));
        assertEquals(Optional.of("unsupported_claim"), guardrail.rejectExplanation(GOOD_EN, "ថ្ងៃស្អែកនឹងត្រជាក់ជាងនេះ។", hot));
        assertEquals(Optional.of("unsupported_claim"), guardrail.rejectExplanation(GOOD_EN, "សូមលេបថ្នាំ។", hot));
        assertEquals(Optional.of("bad_khmer_field"), guardrail.rejectExplanation(GOOD_EN, null, hot));
    }

    @Test void onlyPublicAlertsAreExplainedAndTheFixedTextStaysTheSame() {
        var gemini = mock(GeminiClient.class);
        var properties = new AlertSafetyProperties();
        var analyzer = new AlertContentAnalyzer(gemini, JSON, renderer, guardrail, properties);
        when(gemini.isConfigured()).thenReturn(true);
        assertFalse(analyzer.canExplain(AlertType.PUBLIC_HAZARD, "TEMP_C"), "off by default");
        properties.setAiExplanationEnabled(true);
        assertTrue(analyzer.canExplain(AlertType.PUBLIC_HAZARD, "TEMP_C"));
        assertFalse(analyzer.canExplain(AlertType.PUBLIC_HAZARD, "FLOOD"));
        for (AlertType personal : List.of(AlertType.PERSONAL_REMINDER, AlertType.PERSONAL_ADVISORY, AlertType.BRIEFING)) {
            assertFalse(analyzer.canExplain(personal, "TEMP_C"));
        }

        String fixed = AlertMessageRenderer.plainText(hot, false);
        assertFalse(fixed.contains("AI"));
        hot.setExplanationEn(GOOD_EN);
        hot.setExplanationKh(GOOD_KH);
        String[] around = AlertMessageRenderer.plainText(hot, false).split("💡 ការពន្យល់ដោយ AI \\(អាចមានកំហុស\\)៖ " + GOOD_KH + "\n\n");
        assertEquals(fixed, String.join("", around));
        assertTrue(AlertMessageRenderer.html(hot, true).contains(GOOD_EN));
    }

    static WeatherAlert alert(AlertEvidence e, AlertType type, Content c) {
        return WeatherAlert.builder().alertType(type.name()).metric(e.metric()).severity(e.severity().name()).locationCode(e.locationCode())
                .locationNameEn(e.locationNameEn()).locationNameKh(e.locationNameKh()).provider(e.provider()).evidenceKind(e.kind().name())
                .evidenceScope(e.scope().name()).observedAt(e.observedAt()).validFrom(e.validFrom()).validTo(e.validTo())
                .happeningEn(c.happeningEn()).happeningKh(c.happeningKh()).impactEn(c.impactEn()).impactKh(c.impactKh())
                .solutionEn(c.solutionEn()).solutionKh(c.solutionKh()).active(true).build();
    }

    // 39
    @Test void everyChannelShowsNameUnitPeriodSourceAndDisclaimer() {
        var e = rain(38.5, AlertSeverity.HIGH, noon);
        var a = alert(e, AlertType.PUBLIC_HAZARD, renderer.content(e, AlertType.PUBLIC_HAZARD, 35., null));
        for (boolean en : new boolean[]{true, false}) {
            for (String text : List.of(AlertMessageRenderer.plainText(a, en), AlertMessageRenderer.html(a, en).replace("&#39;", "'"))) {
                assertTrue(text.contains(en ? "Tuek L'ak Ti Muoy, Phnom Penh" : "ទឹកល្អក់ទី ១, រាជធានីភ្នំពេញ"), text);
                assertTrue(text.contains("38.5 mm"));
                assertTrue(text.contains(en ? "over the preceding hour" : "ក្នុងមួយម៉ោងមុន"));
                assertTrue(text.contains("Open-Meteo"));
                assertTrue(text.contains("ការព្រមានពិសោធន៍ មិនមែនការព្រមានផ្លូវការទេ · Experimental advisory, not an official warning. Follow MOWRAM / NCDM."));
                assertTrue(text.contains("https://mowram.gov.kh"));
                assertFalse(text.contains("ncdm.gov.kh"));
                assertFalse(text.contains("120404"), "the raw code is not shown");
            }
            assertFalse(AlertMessageRenderer.subject(a, en).contains("120404"));
        }
        assertTrue(a.getHappeningEn().startsWith("Model-estimated"));
        assertFalse(a.getHappeningEn().toLowerCase().contains("measured"));
    }

    @Test void htmlIsEscapedAndWaveWordingIsExact() {
        var e = rain(38.5, AlertSeverity.HIGH, noon).toBuilder().locationNameEn("<script>x</script>").build();
        assertFalse(AlertMessageRenderer.html(alert(e, AlertType.PUBLIC_HAZARD, renderer.content(e, AlertType.PUBLIC_HAZARD, 35., null)), true).contains("<script>"));
        var wave = evidence("COASTAL_WAVE", 2.1, "m", 1440, AlertSeverity.HIGH, noon).toBuilder().primary(new Reading("WAVE_HEIGHT_M", 2.1, "m", 1440)).build();
        assertTrue(renderer.content(wave, AlertType.PUBLIC_HAZARD, 2., null).happeningEn()
                .startsWith("Forecast peak significant wave height in the next 24 hours: 2.1 m"));
    }

    @Test void unitsAreWrittenExactly() {
        assertEquals("38.0 °C", AlertMessageRenderer.format(new Reading("TEMP_C", 38., "°C", 0)));
        assertEquals("UV Index 9.0", AlertMessageRenderer.format(new Reading("UV", 9., "UV Index", 60)));
        assertEquals("45,000 m³/s", AlertMessageRenderer.format(new Reading("DISCHARGE_M3S", 45_000., "m³/s", 1440)));
        assertEquals("0.22 m³/m³", AlertMessageRenderer.format(new Reading("SOIL_MOISTURE", .22, "m³/m³", 0)));
        assertEquals("80%", AlertMessageRenderer.format(new Reading("RAIN_PROBABILITY_PCT", 80., "%", 60)));
    }

    @Test void locationNamesAreRealOrMissing() {
        when(places.getByCode("12")).thenReturn(new LocationSearchResultDto("province", "12", "12", "ភ្នំពេញ", "Phnom Penh", 11., 104.));
        when(places.getByCode("120404")).thenReturn(new LocationSearchResultDto("commune", "120404", "12", "ទឹកល្អក់ទី ១", "Tuek L'ak Ti Muoy", 11., 104.));
        when(places.getByCode("120405")).thenReturn(new LocationSearchResultDto("commune", "120405", "12", "", "120405", 11., 104.));
        when(places.getByCode("99")).thenThrow(new IllegalArgumentException("unknown"));
        var resolver = new AlertLocationResolver(places);
        assertEquals("ទឹកល្អក់ទី ១, រាជធានីភ្នំពេញ", resolver.resolve("120404").orElseThrow().nameKh());
        assertEquals("Tuek L'ak Ti Muoy, Phnom Penh", resolver.resolve("120404").orElseThrow().nameEn());
        assertTrue(resolver.resolve("120405").isEmpty());
        assertTrue(resolver.resolve("99").isEmpty());
    }
}
