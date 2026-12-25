package rupp.co.weather.features.ai.service;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.config.AiUploadLimitFilter;
import rupp.co.weather.features.agriculture.dto.CropProfileDto;
import rupp.co.weather.features.location.dto.LocationSearchResultDto;
import rupp.co.weather.features.location.dto.ProvinceDto;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.List;
import java.util.Random;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.*;

class AdvisorInputTest {

    private static final List<ProvinceDto> PROVINCES = List.of(new ProvinceDto("20", "ខេត្តស្វាយរៀង", "Svay Rieng", "Svay Rieng", null, null, null));
    private static final List<CropProfileDto> CROPS = List.of(
            new CropProfileDto("CORN", "Corn", "ពោត", 0, 0, 0, 0, 0, "", ""), new CropProfileDto("CASHEW", "Cashew", "ស្វាយចន្ទី", 0, 0, 0, 0, 0, "", ""));

    private static String crop(String question) {
        return CropNameMatcher.find(question, CROPS, PROVINCES);
    }

    @Test void cropNamesAreWholeWordsAndPlacesAreNotCrops() {
        assertNull(crop("What is the price of the plan?"));
        assertNull(crop("The corner of my field is wet"));
        assertNull(crop("អាកាសធាតុនៅស្វាយរៀងថ្ងៃនេះ?"));
        assertEquals("RICE_WET", crop("Should I water my rice today?"));
        assertEquals("RICE_DRY", crop("dry-season rice in May"));
        assertEquals("CASHEW", crop("ដំណាំស្វាយចន្ទីនៅស្វាយរៀង"));
        assertEquals("MANGO", crop("ដើមស្វាយរបស់ខ្ញុំ"));
        assertEquals("PEPPER", crop("Are my peppers ok?"));
    }

    @Test void theAiGetsTheAveragesAndMayNotPredictAFieldOrAPrice() {
        String prompt = AiAdvisorService.SYSTEM_PROMPT;
        assertTrue(prompt.endsWith(AiAdvisorService.CROP_AVERAGES));
        for (String average : List.of("ordinary rice 3200", "mango 6560", "cassava 12690", "cashew 810", "soybean 1457", "sesame 769")) assertTrue(prompt.contains(average), average);
        assertFalse(AiAdvisorService.CROP_AVERAGES.toLowerCase().contains("rubber"));
        for (String rule : List.of("Never predict the harvest of the user's own field", "not their field", "only for trees that already give fruit", "Never state a price as today's price",
                "Answer farming questions about every crop", "Never state a dose")) assertTrue(prompt.contains(rule), rule);
    }

    @Test void aLongChatKeepsItsNewestPart() {
        assertNull(AiAdvisorService.trimHistory("  "));
        String trimmed = AiAdvisorService.trimHistory("a".repeat(9000) + "END");
        assertEquals(AiAdvisorService.MAX_HISTORY_CHARS, trimmed.length());
        assertTrue(trimmed.endsWith("END"));
    }

    /** A PNG header that claims a huge picture in a file of a few bytes. */
    private static byte[] pngClaiming(int width, int height) throws Exception {
        var chunk = new ByteArrayOutputStream();
        var data = new DataOutputStream(chunk);
        data.writeBytes("IHDR");
        data.writeInt(width);
        data.writeInt(height);
        data.write(new byte[]{8, 2, 0, 0, 0});
        var crc = new CRC32();
        crc.update(chunk.toByteArray());
        var file = new ByteArrayOutputStream();
        var out = new DataOutputStream(file);
        out.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10});
        out.writeInt(13);
        out.write(chunk.toByteArray());
        out.writeInt((int) crc.getValue());
        out.writeInt(0);
        out.writeBytes("IDAT");
        out.writeInt(0x35af061e);
        return file.toByteArray();
    }

    @Test void hugePicturesAreRefusedBeforeTheyAreOpened() throws Exception {
        byte[] bomb = pngClaiming(30_000, 30_000);
        var refused = assertThrows(ApiException.class, () -> CropPhoto.requireSafeSize(bomb, "image/png"));
        assertTrue(refused.getMessage().contains("25 megapixels"));
        byte[] normal = pngClaiming(4000, 3000);
        assertDoesNotThrow(() -> CropPhoto.requireSafeSize(normal, "image/png"));
        assertThrows(ApiException.class, () -> CropPhoto.requireSafeSize(new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12}, "image/jpeg"));
    }

    @Test void normalPhotosAreMadeSmaller() throws Exception {
        var picture = new BufferedImage(1600, 1200, BufferedImage.TYPE_INT_RGB);
        var random = new Random(1);
        for (int x = 0; x < 1600; x++) for (int y = 0; y < 1200; y++) picture.setRGB(x, y, new Color(random.nextInt(0xFFFFFF)).getRGB());
        var file = new ByteArrayOutputStream();
        ImageIO.write(picture, "png", file);
        CropPhoto small = CropPhoto.shrink(file.toByteArray(), "image/png");
        assertEquals("image/jpeg", small.mimeType());
        assertTrue(small.bytes().length < file.size());
        assertEquals(1024, ImageIO.read(new ByteArrayInputStream(small.bytes())).getWidth());
    }

    @Test void theOpenRouteRefusesBodiesAbovePhotoSize() throws Exception {
        for (var big : List.of(true, false)) {
            var request = new MockHttpServletRequest("POST", "/api/v1/ai/ask-stream") {
                @Override public long getContentLengthLong() { return big ? 20_000_000L : 5_000_000L; }
            };
            var response = new MockHttpServletResponse();
            new AiUploadLimitFilter().doFilter(request, response, new MockFilterChain());
            assertEquals(big ? 413 : 200, response.getStatus());
        }
    }

    @Test void theFallbackSpeaksTheUsersLanguageAndHidesServerSettings() {
        var place = new LocationSearchResultDto("province", "12", "12", "ភ្នំពេញ", "Phnom Penh", 11.5, 104.9);
        String en = AiAdvisorService.buildFallbackAnswer(false, place, null, null, null);
        String km = AiAdvisorService.buildFallbackAnswer(true, place, null, null, null);
        assertTrue(en.contains("not counted") && en.contains("Phnom Penh"));
        assertTrue(km.contains("ភ្នំពេញ") && !km.contains("cannot"));
        for (String text : List.of(en, km)) assertFalse(text.contains("GEMINI") || text.contains("AI_ENABLED"));
    }
}
