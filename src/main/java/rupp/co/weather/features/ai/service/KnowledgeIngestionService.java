package rupp.co.weather.features.ai.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.reader.pdf.PagePdfDocumentReader;
import org.springframework.ai.reader.pdf.config.PdfDocumentReaderConfig;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.ai.config.AiProperties;
import rupp.co.weather.features.ai.domain.KnowledgeDocument;
import rupp.co.weather.features.ai.dto.KnowledgeDocumentDto;
import rupp.co.weather.features.ai.repository.KnowledgeDocumentRepository;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;

/**
 * Standard Spring AI ETL & RAG pipeline for Enterprise PDF Knowledge Documents:
 * Multipart PDF -> MinIO Storage -> PagePdfDocumentReader -> TokenTextSplitter -> PgVectorStore.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeIngestionService {

    private static final long MAX_PDF_BYTES = 25L * 1024 * 1024;

    private final ObjectProvider<VectorStore> vectorStoreProvider;
    private final MinioStorageService minioStorageService;
    private final KnowledgeDocumentRepository documentRepository;
    private final JdbcTemplate jdbcTemplate;
    private final AiProperties aiProperties;

    public KnowledgeDocumentDto ingestPdf(
            MultipartFile file,
            String title,
            String category,
            String cropCode,
            Long uploadedBy
    ) {
        if (file == null || file.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PDF file is required.");
        }
        if (file.getSize() > MAX_PDF_BYTES) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PDF exceeds maximum size of 25 MB.");
        }

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Unable to read uploaded PDF file.");
        }
        if (!isPdfHeader(bytes)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Only valid PDF files (%PDF-) are accepted.");
        }

        String originalName = file.getOriginalFilename() != null ? file.getOriginalFilename() : "document.pdf";
        String resolvedTitle = (title != null && !title.isBlank()) ? title.trim() : originalName;
        String resolvedCategory = (category != null && !category.isBlank())
                ? category.trim().toUpperCase(Locale.ROOT) : "AGRICULTURE";
        String resolvedCrop = (cropCode != null && !cropCode.isBlank())
                ? cropCode.trim().toUpperCase(Locale.ROOT) : null;

        // 1. Persist original PDF in MinIO (if enabled)
        String storageKey = minioStorageService.uploadPdf(originalName, bytes);

        // 2. Extract pages via Spring AI PagePdfDocumentReader
        ByteArrayResource resource = new ByteArrayResource(bytes) {
            @Override
            public String getFilename() {
                return originalName;
            }
        };
        PagePdfDocumentReader pdfReader = new PagePdfDocumentReader(
                resource,
                PdfDocumentReaderConfig.builder()
                        .withPagesPerDocument(1)
                        .build()
        );
        List<Document> pageDocs = pdfReader.read();
        if (pageDocs.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PDF contains no extractable text.");
        }

        // 3. Save document metadata first so we have its ID for vector metadata tagging
        KnowledgeDocument entity = documentRepository.save(KnowledgeDocument.builder()
                .title(resolvedTitle)
                .fileName(originalName)
                .category(resolvedCategory)
                .cropCode(resolvedCrop)
                .storageBucket(storageKey != null ? minioStorageService.getBucket() : null)
                .storageKey(storageKey)
                .fileSizeBytes(bytes.length)
                .pageCount(pageDocs.size())
                .chunkCount(0)
                .status("PROCESSING")
                .uploadedBy(uploadedBy)
                .uploadedAt(OffsetDateTime.now())
                .build());

        // 4. Chunk via Spring AI TokenTextSplitter and tag metadata for citation & cleanup
        TokenTextSplitter splitter = TokenTextSplitter.builder().build();
        List<Document> chunks = splitter.apply(pageDocs);
        for (Document chunk : chunks) {
            chunk.getMetadata().put("document_id", String.valueOf(entity.getId()));
            chunk.getMetadata().put("title", resolvedTitle);
            chunk.getMetadata().put("file_name", originalName);
            chunk.getMetadata().put("category", resolvedCategory);
            if (resolvedCrop != null) {
                chunk.getMetadata().put("crop_code", resolvedCrop);
            }
        }

        // 5. Embed & store in PostgreSQL pgvector via Spring AI VectorStore
        VectorStore vectorStore = vectorStoreProvider.getIfAvailable();
        if (vectorStore != null && aiProperties.isConfigured()) {
            try {
                vectorStore.add(chunks);
                entity.setChunkCount(chunks.size());
                entity.setStatus("INDEXED");
                log.info("Indexed PDF '{}' (id={}, pages={}, chunks={}) into pgvector",
                        resolvedTitle, entity.getId(), pageDocs.size(), chunks.size());
            } catch (Exception ex) {
                log.error("Failed to embed/index PDF '{}' into pgvector: {}", resolvedTitle, ex.getMessage());
                entity.setStatus("EMBEDDING_FAILED");
                documentRepository.save(entity);
                throw new ApiException(HttpStatus.BAD_GATEWAY,
                        "PDF stored, but embedding into pgvector failed: " + ex.getMessage());
            }
        } else {
            entity.setChunkCount(0);
            entity.setStatus("STORED_PENDING_AI");
            log.warn("AI is disabled or API key missing — stored PDF '{}' without vector embeddings", resolvedTitle);
        }

        return KnowledgeDocumentDto.from(documentRepository.save(entity));
    }

    /**
     * Semantic similarity search over PostgreSQL pgvector using Spring AI VectorStore.
     */
    public List<Document> searchRelevantChunks(String query) {
        VectorStore vectorStore = vectorStoreProvider.getIfAvailable();
        if (vectorStore == null || !aiProperties.isConfigured() || query == null || query.isBlank()) {
            return List.of();
        }
        try {
            SearchRequest request = SearchRequest.builder()
                    .query(query)
                    .topK(Math.max(1, aiProperties.getRagTopK()))
                    .similarityThreshold(aiProperties.getRagSimilarityThreshold())
                    .build();
            List<Document> results = vectorStore.similaritySearch(request);
            return results != null ? results : List.of();
        } catch (Exception ex) {
            log.warn("pgvector similarity search failed ({}) — continuing with live weather context only",
                    ex.getMessage());
            return List.of();
        }
    }

    public List<KnowledgeDocumentDto> listDocuments() {
        return documentRepository.findAllByOrderByUploadedAtDesc()
                .stream()
                .map(KnowledgeDocumentDto::from)
                .toList();
    }

    public void deleteDocument(Long id) {
        KnowledgeDocument doc = documentRepository.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Knowledge document not found: " + id));

        int deletedVectors = jdbcTemplate.update(
                "DELETE FROM vector_store WHERE metadata->>'document_id' = ?",
                String.valueOf(id)
        );
        minioStorageService.deleteObject(doc.getStorageBucket(), doc.getStorageKey());
        documentRepository.delete(doc);
        log.info("Deleted knowledge document id={} '{}' ({} vector chunks removed)",
                id, doc.getTitle(), deletedVectors);
    }

    private boolean isPdfHeader(byte[] bytes) {
        return bytes != null && bytes.length >= 5
                && bytes[0] == '%'
                && bytes[1] == 'P'
                && bytes[2] == 'D'
                && bytes[3] == 'F'
                && bytes[4] == '-';
    }
}
