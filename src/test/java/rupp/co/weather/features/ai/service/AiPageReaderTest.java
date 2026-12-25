package rupp.co.weather.features.ai.service;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.text.PDFTextStripper;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.ai.client.GeminiClient;
import rupp.co.weather.features.ai.config.AiProperties;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** The AI is always a stand-in here. */
@Testcontainers(disabledWithoutDocker = true)
class AiPageReaderTest {

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"));
    static JdbcTemplate db;

    private final MinioStorageService storage = mock(MinioStorageService.class);
    private final GeminiClient ai = mock(GeminiClient.class);
    private final KnowledgeIngestionService ingestion = mock(KnowledgeIngestionService.class);
    private final AiProperties properties = new AiProperties();
    private AiPageReader reader;

    @BeforeAll static void migrate() {
        var source = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(source).locations("classpath:db/migration").load().migrate();
        db = new JdbcTemplate(source);
    }

    @BeforeEach void prepare() {
        db.update("DELETE FROM knowledge_documents");
        db.update("DELETE FROM ai_page_budget");
        when(ai.isConfigured()).thenReturn(true);
        when(storage.isEnabled()).thenReturn(true);
        reader = new AiPageReader(db, storage, ai, properties, ingestion);
        when(ingestion.indexReadPages(anyLong(), anyList())).thenAnswer(call -> db.update("UPDATE knowledge_documents SET status='INDEXED' WHERE id=?", (Long) call.getArgument(0)) == 1);
    }

    private static byte[] pdf(int pages) throws Exception {
        try (PDDocument document = new PDDocument()) {
            for (int i = 1; i <= pages; i++) {
                PDPage page = new PDPage(PDRectangle.A4);
                document.addPage(page);
                try (var content = new PDPageContentStream(document, page)) {
                    content.beginText();
                    content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 20);
                    content.newLineAtOffset(60, 700);
                    content.showText("scrambled text of page " + i);
                    content.endText();
                }
            }
            var out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        }
    }

    private long document(int pages, String status) throws Exception {
        long id = db.queryForObject("INSERT INTO knowledge_documents (title, file_name, storage_bucket, storage_key, page_count, status) VALUES ('t', 't.pdf', 'b', ?, ?, ?) RETURNING id", Long.class, "k" + pages, pages, status);
        when(storage.downloadObject("b", "k" + pages)).thenReturn(pdf(pages));
        return id;
    }

    private String state(long id) {
        return db.queryForObject("SELECT status || '|' || coalesce(ai_note, '') FROM knowledge_documents WHERE id=?", String.class, id);
    }

    /** Answers each asked page, and remembers what was asked. */
    private List<String> answering() {
        List<String> asked = new ArrayList<>();
        when(ai.streamAnswer(any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
            String question = call.getArgument(1);
            asked.add(question);
            StringBuilder answer = new StringBuilder();
            for (String n : question.replaceAll("[^0-9,]", "").split(",")) answer.append("=== PAGE ").append(n).append(" ===\nRice text of page ").append(n).append("\n");
            return answer.toString();
        });
        return asked;
    }

    @Test void onlyDocumentsWithoutUsefulTextWaitForTheAi() {
        assertNull(PagePictures.reason("Rice guide", List.of(new Document("Rice needs water. ".repeat(40)))));
        assertTrue(PagePictures.reason("Rice guide", List.of()).contains("scan"));
        assertTrue(PagePictures.reason("Rice guide", List.of(new Document("7"))).contains("scan"));
        assertTrue(PagePictures.reason("Rice guide", List.of(new Document("ស្រូវត្រូវការទឹក ".repeat(60)))).contains("Khmer"));
        assertTrue(PagePictures.reason("odc សៀវភៅស្រូវ", List.of(new Document("RsUvRtUvkarTwk ".repeat(60)))).contains("Khmer"), "an old Khmer font looks like Latin letters");
        assertNull(PagePictures.reason("Rice guide", List.of(new Document("Rice (ស្រូវ) needs water. ".repeat(40)))), "a few Khmer words are fine");
    }

    @Test void theAiSeesPicturesAndNotTheStoredText() throws Exception {
        byte[] pictures = PagePictures.of(pdf(3), List.of(1, 3));
        try (PDDocument document = Loader.loadPDF(pictures)) {
            assertEquals(2, document.getNumberOfPages());
            assertEquals("", new PDFTextStripper().getText(document).strip());
            assertTrue(document.getPage(0).getResources().getXObjectNames().iterator().hasNext());
        }
        assertTrue(pictures.length < 400_000);
        assertEquals(0, PagePictures.count("broken".getBytes()));
    }

    @Test void answersAreSplitIntoPages() {
        assertEquals(Map.of(4, "Rice", 5, ""), AiPageReader.pagesOf("=== PAGE 4 ===\nRice\n**=== PAGE 5 ===**\n(no text)", List.of(4, 5, 6)));
        assertEquals(Map.of(4, "Rice"), AiPageReader.pagesOf("=== PAGE 4 ===\nRice\n=== PAGE 9 ===\nnot asked", List.of(4)));
        assertEquals(Map.of(7, "Only text"), AiPageReader.pagesOf("Only text", List.of(7)));
        assertTrue(AiPageReader.pagesOf("Only text", List.of(7, 8)).isEmpty(), "nobody knows which page this is");
        assertEquals(Map.of(1, "Rice"), AiPageReader.pagesOf("=== PAGE 1 ===\nRice\n=== PAGE 2 ===\nhalf of" + GeminiClient.CUT_SHORT, List.of(1, 2)));
        assertEquals(Map.of(2, "half of"), AiPageReader.pagesOf("=== PAGE 2 ===\nhalf of" + GeminiClient.CUT_SHORT, List.of(2)));
        assertTrue(AiPageReader.pagesOf("=== PAGE 1 ===\nស្រូវត្រូវការទឹក", List.of(1)).isEmpty(), "Khmer that was only copied");
        assertTrue(AiPageReader.pagesOf(null, List.of(1)).isEmpty());
        assertEquals(Map.of(1, "x"), AiPageReader.pagesOf("=== PAGE 99999999999 ===\nx", List.of(1)), "one page was asked, so it is clear");
    }

    @Test void aDocumentIsReadOnceAfterAnAdministratorStartsIt() throws Exception {
        var asked = answering();
        long id = document(7, "NEEDS_AI");
        reader.work();
        assertTrue(asked.isEmpty(), "nothing is sent before an administrator starts it");
        reader.start(id);
        reader.work();
        assertEquals(3, asked.size());
        assertEquals("INDEXED|", state(id));
        assertEquals(7, reader.status().usedToday());
        var pages = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(ingestion).indexReadPages(eq(id), pages.capture());
        Document last = (Document) pages.getValue().getLast();
        assertEquals("Rice text of page 7", last.getText());
        assertEquals(7, last.getMetadata().get("page_number"));
        assertEquals(true, last.getMetadata().get(KnowledgeIngestionService.READ_BY_AI));
        verify(ai, times(3)).streamAnswer(eq(AiPageReader.PROMPT), any(), any(), eq("application/pdf"), any(), any());
        assertThrows(ApiException.class, () -> reader.start(id));
        reader.work();
        assertEquals(3, asked.size());
    }

    @Test void theDailyNumberIsNeverPassedAndTheRestFollowsTomorrow() throws Exception {
        var asked = answering();
        properties.setReaderDailyPages(5);
        long id = document(7, "AI_QUEUED");
        reader.work();
        assertEquals(1, asked.size());
        assertTrue(state(id).startsWith("AI_QUEUED|Today's pages are used up"), state(id));
        db.update("UPDATE ai_page_budget SET day = day - 1");
        reader.work();
        db.update("UPDATE ai_page_budget SET day = day - 2 WHERE day = (SELECT max(day) FROM ai_page_budget)");
        reader.work();
        assertEquals("INDEXED|", state(id));
        assertEquals(List.of("1,2,3", "4,5,6", "7"), asked.stream().map(q -> q.replaceAll("[^0-9,]", "")).map(q -> q.replaceAll("^,+|,+$", "")).toList());
    }

    @Test void anAiThatDoesNotAnswerIsTriedAgainButNotForever() throws Exception {
        when(ai.streamAnswer(any(), any(), any(), any(), any(), any())).thenThrow(new IllegalStateException("busy"));
        long id = document(2, "AI_QUEUED");
        reader.work();
        assertTrue(state(id).startsWith("AI_QUEUED|Page 1 gave no usable answer"), state(id));
        for (int i = 0; i < 6; i++) reader.work();
        assertTrue(state(id).startsWith("AI_FAILED|Page 1 could not be read"), state(id));
        verify(ai, times(5)).streamAnswer(any(), any(), any(), any(), any(), any());
        reset(ai);
        when(ai.isConfigured()).thenReturn(true);
        answering();
        reader.start(id);
        reader.work();
        assertEquals("INDEXED|", state(id));
    }

    @Test void stoppingKeepsThePagesAndDamagedFilesAreReported() throws Exception {
        answering();
        properties.setReaderDailyPages(3);
        long id = document(6, "AI_QUEUED");
        reader.work();
        reader.stop(id);
        assertTrue(state(id).startsWith("NEEDS_AI"));
        assertEquals(3, db.queryForObject("SELECT count(*) FROM ai_page_reads WHERE document_id=?", Integer.class, id));
        assertThrows(ApiException.class, () -> reader.stop(id));

        long broken = document(1, "AI_QUEUED");
        when(storage.downloadObject("b", "k1")).thenReturn("broken".getBytes());
        reader.work();
        assertTrue(state(broken).startsWith("AI_FAILED|The file is damaged"), state(broken));
    }

    @Test void withoutGeminiNothingCanStart() throws Exception {
        long id = document(1, "NEEDS_AI");
        properties.setProvider("openai_compatible");
        assertFalse(reader.status().available());
        assertThrows(ApiException.class, () -> reader.start(id));
        db.update("UPDATE knowledge_documents SET status='AI_QUEUED'");
        reader.work();
        verify(ai, never()).streamAnswer(any(), any(), any(), any(), any(), any());
    }

    @Test void readingEverythingByItselfMustBeSwitchedOn() throws Exception {
        var asked = answering();
        long id = document(1, "NEEDS_AI");
        reader.work();
        assertTrue(asked.isEmpty());
        properties.setReaderAuto(true);
        reader.work();
        assertEquals("INDEXED|", state(id));
    }

    @Test void aFailedSearchPreparationDoesNotRunInCircles() throws Exception {
        var asked = answering();
        reset(ingestion);
        when(ingestion.indexReadPages(anyLong(), anyList())).thenReturn(false);
        document(1, "AI_QUEUED");
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(20), () -> reader.work());
        verify(ingestion, times(1)).indexReadPages(anyLong(), anyList());
        reader.work();
        assertEquals(1, asked.size(), "the pages are not paid for twice");
    }
}
