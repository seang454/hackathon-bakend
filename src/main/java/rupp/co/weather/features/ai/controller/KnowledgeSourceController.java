package rupp.co.weather.features.ai.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.ai.domain.KnowledgeDocument;
import rupp.co.weather.features.ai.repository.KnowledgeDocumentRepository;
import rupp.co.weather.features.ai.service.MinioStorageService;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

@RestController
@RequestMapping("/api/v1/ai/sources")
@RequiredArgsConstructor
@Tag(name = "AI Sources", description = "Public read-only viewer for cited Cambodia agricultural PDF manuals stored in MinIO")
public class KnowledgeSourceController {

    private final KnowledgeDocumentRepository documentRepository;
    private final MinioStorageService minioStorageService;

    @GetMapping("/{id}/pdf")
    @Operation(summary = "Open a cited PDF document inline by document ID")
    public ResponseEntity<byte[]> viewPdfById(@PathVariable Long id) {
        KnowledgeDocument doc = documentRepository.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Cited PDF document not found."));
        return streamPdf(doc);
    }

    @GetMapping("/pdf")
    @Operation(summary = "Open a cited PDF document inline by its title")
    public ResponseEntity<byte[]> viewPdfByTitle(@RequestParam("title") String title) {
        String cleaned = title == null ? "" : title.replaceAll("\\s*\\(p\\.\\d+\\)\\s*$", "").trim();
        if (cleaned.isBlank()) {
            throw ApiException.badRequest("Document title is required.");
        }
        KnowledgeDocument doc = documentRepository.findFirstByTitleIgnoreCase(cleaned)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Cited PDF document not found: " + cleaned));
        return streamPdf(doc);
    }

    private ResponseEntity<byte[]> streamPdf(KnowledgeDocument doc) {
        byte[] bytes = minioStorageService.downloadObject(doc.getStorageBucket(), doc.getStorageKey());
        if (bytes == null || bytes.length == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "PDF file is not available in storage.");
        }
        String filename = (doc.getFileName() != null && !doc.getFileName().isBlank())
                ? doc.getFileName()
                : doc.getTitle() + ".pdf";
        ContentDisposition disposition = ContentDisposition.inline()
                .filename(filename, StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .cacheControl(CacheControl.maxAge(Duration.ofHours(24)).cachePublic())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .body(bytes);
    }
}
