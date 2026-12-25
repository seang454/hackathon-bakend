package rupp.co.weather.features.ai.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import rupp.co.weather.features.ai.dto.KnowledgeDocumentDto;
import rupp.co.weather.features.ai.service.KnowledgeIngestionService;
import rupp.co.weather.features.auth.service.JwtService;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/ai/documents")
@RequiredArgsConstructor
@Tag(name = "AI Knowledge Base (Admin)", description = "Upload and manage enterprise PDF manuals indexed in PostgreSQL pgvector + MinIO")
public class KnowledgeDocumentController {

    private final KnowledgeIngestionService ingestionService;
    private final rupp.co.weather.features.ai.service.AiPageReader pageReader;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Upload a PDF document (MinIO + Spring AI PagePdfDocumentReader + pgvector)")
    public KnowledgeDocumentDto uploadPdf(
            @RequestParam("file") MultipartFile file,
            @RequestParam(required = false) String title,
            @RequestParam(defaultValue = "AGRICULTURE") String category,
            @RequestParam(required = false) String cropCode,
            @AuthenticationPrincipal JwtService.JwtPrincipal principal
    ) {
        Long userId = principal != null ? principal.userId() : null;
        return ingestionService.ingestPdf(file, title, category, cropCode, userId);
    }

    @GetMapping
    @Operation(summary = "List all uploaded enterprise PDF knowledge documents")
    public List<KnowledgeDocumentDto> listDocuments() {
        return ingestionService.listDocuments();
    }

    @GetMapping("/reader")
    @Operation(summary = "Pages of Khmer PDFs and scans that the AI may read per day, and how many were used today")
    public rupp.co.weather.features.ai.service.AiPageReader.Status readerStatus() {
        return pageReader.status();
    }

    @PostMapping("/{id}/read")
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    @Operation(summary = "Let the AI read the pages of a Khmer PDF or scan. Uses the AI account, within the daily number of pages")
    public void startReading(@PathVariable long id) {
        pageReader.start(id);
    }

    @DeleteMapping("/{id}/read")
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    @Operation(summary = "Stop reading. Pages that were read are kept")
    public void stopReading(@PathVariable long id) {
        pageReader.stop(id);
    }

    @PostMapping("/sync-minio")
    @Operation(summary = "Manually sync new or updated PDFs dropped directly into MinIO (e.g. by Python scraper)")
    public Map<String, Object> syncFromMinio() {
        return ingestionService.syncFromMinio();
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "Delete a PDF document from MinIO, PostgreSQL, and pgvector")
    public Map<String, Object> deleteDocument(@PathVariable Long id) {
        ingestionService.deleteDocument(id);
        return Map.of("deleted", true, "id", id);
    }
}
