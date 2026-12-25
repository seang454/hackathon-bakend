package rupp.co.weather.features.ai.service;

import org.junit.jupiter.api.Test;
import rupp.co.weather.features.ai.client.GeminiClient;

import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PdfSearchWordsTest {

    private static final String KHMER = "តើជំងឺអ្វីវាយប្រហារម្រេចនៅកំពត?";
    private final GeminiClient ai = mock(GeminiClient.class);
    private final PdfSearchWords words = new PdfSearchWords(ai);

    @Test void anEnglishQuestionNeedsNoExtraRequest() {
        assertEquals("What disease attacks pepper? pepper Kampot", words.of(" What disease attacks pepper? ", "PEPPER", "Kampot").join());
        assertEquals("How to grow durian?", words.of("How to grow durian?", "CUSTOM", null).join());
        assertEquals("Rice rice wet", words.of("Rice", "RICE_WET", null).join());
        verifyNoInteractions(ai);
    }

    @Test void aKhmerQuestionIsSearchedInEnglishAndAskedOnce() {
        when(ai.isConfigured()).thenReturn(true);
        when(ai.generateAnswer(eq(PdfSearchWords.PROMPT), eq(KHMER))).thenReturn("**black pepper disease**\nfoot rot Phytophthora ម្រេច Kampot");
        assertEquals("black pepper disease foot rot Phytophthora Kampot pepper Kampot", words.of(KHMER, "PEPPER", "Kampot").join());
        assertEquals("black pepper disease foot rot Phytophthora Kampot", words.of(KHMER, null, null).join());
        verify(ai, times(1)).generateAnswer(any(), any());
    }

    @Test void withoutAnEnglishReplyTheCropAndPlaceAreSearched() {
        assertEquals("pepper Kampot", words.of(KHMER, "PEPPER", "Kampot").join(), "the AI is switched off");
        when(ai.isConfigured()).thenReturn(true);
        when(ai.generateAnswer(any(), any())).thenReturn(null, "ម្រេច", "  ").thenThrow(new IllegalStateException("busy"));
        for (int i = 0; i < 4; i++) assertEquals("pepper Kampot", words.of(KHMER, "PEPPER", "Kampot").join());
        assertEquals("", words.of(KHMER, null, null).join(), "an empty search finds nothing and asks nothing");
    }

    @Test void aSlowReplyDoesNotHoldUpTheAnswer() {
        when(ai.isConfigured()).thenReturn(true);
        var never = new CountDownLatch(1);
        when(ai.generateAnswer(any(), any())).thenAnswer(call -> {
            never.await();
            return "late";
        });
        long begin = System.nanoTime();
        assertEquals("Kampot", words.of(KHMER, null, "Kampot").join());
        assertTrue(System.nanoTime() - begin < PdfSearchWords.LIMIT.plusSeconds(3).toNanos());
        never.countDown();
    }

    @Test void longTextIsShortenedOnBothSides() {
        when(ai.isConfigured()).thenReturn(true);
        when(ai.generateAnswer(any(), argThat(q -> q.length() <= 600))).thenReturn("rice ".repeat(200));
        assertTrue(words.of("ស្រូវ".repeat(200), null, null).join().length() <= 300);
    }
}
