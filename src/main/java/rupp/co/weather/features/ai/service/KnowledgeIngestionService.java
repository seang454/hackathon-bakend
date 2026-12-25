package rupp.co.weather.features.ai.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Standard Spring AI ETL & RAG pipeline for Enterprise PDF Knowledge Documents:
 * - Admin upload: Multipart PDF -> MinIO -> PagePdfDocumentReader -> TokenTextSplitter -> PgVectorStore
 * - Automatic MinIO sync: Scans bucket (e.g. from Python scraper) -> skips unchanged ETags -> indexes new/updated PDFs
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeIngestionService {

    private static final long MAX_PDF_BYTES = 25L * 1024 * 1024;
    private static final int VECTOR_BATCH_SIZE = 64;
    /** Marks text that the AI wrote from a picture of the page. */
    static final String READ_BY_AI = "read_by_ai";
    /** Known and not to be tried again until the file changes. Before, every scan was opened again every 15 minutes. */
    private static final Set<String> SETTLED = Set.of("INDEXED", "NEEDS_AI", "AI_QUEUED", "AI_FAILED");
    private static final Set<String> KNOWN_CROPS = Set.of(
            "RICE_WET", "RICE_DRY", "CASSAVA", "VEGETABLES", "CORN", "PEPPER"
    );

    private final ObjectProvider<VectorStore> vectorStoreProvider;
    private final MinioStorageService minioStorageService;
    private final KnowledgeDocumentRepository documentRepository;
    private final JdbcTemplate jdbcTemplate;
    private final AiProperties aiProperties;

    private final AtomicBoolean minioSyncing = new AtomicBoolean(false);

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

        MinioStorageService.UploadResult upload = minioStorageService.uploadPdf(originalName, bytes);
        String bucket = upload != null ? minioStorageService.getBucket() : null;
        String key = upload != null ? upload.objectKey() : null;
        String etag = upload != null ? upload.etag() : null;

        return indexPdfBytes(
                null, bytes, originalName, resolvedTitle, resolvedCategory, resolvedCrop,
                bucket, key, etag, uploadedBy, true
        );
    }

    /**
     * Scans MinIO bucket for PDFs dropped directly (e.g. by a Python scraper) and indexes
     * any new or updated (ETag changed) PDFs into PostgreSQL pgvector in parallel.
     */
    public Map<String, Object> syncFromMinio() {
        if (!minioStorageService.isEnabled()) {
            return Map.of("status", "SKIPPED", "reason", "MinIO is disabled (MINIO_ENABLED=false)");
        }
        if (!minioSyncing.compareAndSet(false, true)) {
            return Map.of("status", "ALREADY_RUNNING");
        }

        int scanned = 0;
        AtomicInteger indexed = new AtomicInteger();
        AtomicInteger updated = new AtomicInteger();
        AtomicInteger skipped = new AtomicInteger();
        AtomicInteger failed = new AtomicInteger();
        AtomicInteger processed = new AtomicInteger();
        String bucket = minioStorageService.getBucket();

        try {
            List<MinioStorageService.MinioPdfObject> objects = minioStorageService.listPdfObjects();
            scanned = objects.size();

            // Preload all existing documents in 1 DB query instead of N queries
            Map<String, KnowledgeDocument> existingByKey = documentRepository.findByStorageBucket(bucket)
                    .stream()
                    .filter(doc -> doc.getStorageKey() != null)
                    .collect(Collectors.toMap(
                            KnowledgeDocument::getStorageKey,
                            Function.identity(),
                            (a, b) -> a
                    ));

            List<MinioStorageService.MinioPdfObject> pending = new ArrayList<>();
            for (MinioStorageService.MinioPdfObject obj : objects) {
                if (obj.sizeBytes() <= 0 || obj.sizeBytes() > MAX_PDF_BYTES) {
                    log.warn("Skipping MinIO PDF {} (invalid size {} bytes)", obj.objectKey(), obj.sizeBytes());
                    skipped.incrementAndGet();
                    continue;
                }
                KnowledgeDocument existing = existingByKey.get(obj.objectKey());
                if (existing != null
                        && Objects.equals(existing.getStorageEtag(), obj.etag())
                        && SETTLED.contains(existing.getStatus())) {
                    skipped.incrementAndGet();
                    continue;
                }
                pending.add(obj);
            }

            int totalPending = pending.size();
            int workers = Math.max(1, Math.min(8, aiProperties.getSyncConcurrency()));
            if (totalPending > 0) {
                log.info("Starting parallel MinIO PDF sync: pending={} (skipped={}, workers={})",
                        totalPending, skipped.get(), workers);

                ExecutorService pool = Executors.newFixedThreadPool(workers);
                try {
                    List<Future<?>> futures = new ArrayList<>(totalPending);
                    for (MinioStorageService.MinioPdfObject obj : pending) {
                        KnowledgeDocument existing = existingByKey.get(obj.objectKey());
                        futures.add(pool.submit(() -> {
                            try {
                                byte[] bytes = minioStorageService.downloadObject(bucket, obj.objectKey());
                                if (!isPdfHeader(bytes)) {
                                    log.warn("Skipping MinIO object {} — not a valid %PDF- file", obj.objectKey());
                                    failed.incrementAndGet();
                                    return;
                                }

                                String fileName = extractFileName(obj.objectKey());
                                String title = humanizeTitle(fileName);
                                String category = inferCategoryFromKey(obj.objectKey());
                                String cropCode = inferCropFromKey(obj.objectKey());

                                indexPdfBytes(
                                        existing, bytes, fileName, title, category, cropCode,
                                        bucket, obj.objectKey(), obj.etag(), null, false
                                );

                                if (existing != null) {
                                    updated.incrementAndGet();
                                } else {
                                    indexed.incrementAndGet();
                                }
                            } catch (Exception | StackOverflowError ex) {
                                failed.incrementAndGet();
                                log.warn("Failed to sync MinIO PDF {}: {}", obj.objectKey(), ex.toString());
                            } finally {
                                int done = processed.incrementAndGet();
                                if (done % 10 == 0 || done == totalPending) {
                                    log.info("MinIO PDF sync progress: {}/{} (indexed={}, updated={}, failed={})",
                                            done, totalPending, indexed.get(), updated.get(), failed.get());
                                }
                            }
                        }));
                    }
                    for (Future<?> future : futures) {
                        try {
                            future.get();
                        } catch (Exception ex) {
                            log.warn("Worker task interrupted during MinIO sync: {}", ex.toString());
                        }
                    }
                } finally {
                    pool.shutdown();
                }
            }

            if (indexed.get() > 0 || updated.get() > 0 || failed.get() > 0) {
                log.info("MinIO PDF sync complete: scanned={}, indexed={}, updated={}, skipped={}, failed={}",
                        scanned, indexed.get(), updated.get(), skipped.get(), failed.get());
            }
            return Map.of(
                    "status", "COMPLETED",
                    "bucket", bucket,
                    "scanned", scanned,
                    "indexed", indexed.get(),
                    "updated", updated.get(),
                    "skipped", skipped.get(),
                    "failed", failed.get()
            );
        } finally {
            minioSyncing.set(false);
        }
    }

    private KnowledgeDocumentDto indexPdfBytes(
            KnowledgeDocument existing,
            byte[] bytes,
            String fileName,
            String title,
            String category,
            String cropCode,
            String bucket,
            String storageKey,
            String storageEtag,
            Long uploadedBy,
            boolean throwOnEmbeddingError
    ) {
        List<Document> pageDocs = extractPdfPages(bytes, fileName);
        // The AI needs the stored file to look at the pages, so without MinIO nothing can be done later.
        String needsAi = storageKey == null ? null : PagePictures.reason(title, pageDocs);
        if (pageDocs.isEmpty() && needsAi == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PDF contains no extractable text: " + fileName);
        }
        int pageCount = needsAi == null ? pageDocs.size() : PagePictures.count(bytes);

        KnowledgeDocument entity;
        if (existing != null) {
            jdbcTemplate.update(
                    "DELETE FROM vector_store WHERE metadata->>'document_id' = ?",
                    String.valueOf(existing.getId())
            );
            jdbcTemplate.update("DELETE FROM ai_page_reads WHERE document_id = ?", existing.getId());
            existing.setAiNote(needsAi);
            existing.setTitle(title);
            existing.setFileName(fileName);
            existing.setCategory(category);
            existing.setCropCode(cropCode);
            existing.setStorageEtag(storageEtag);
            existing.setFileSizeBytes(bytes.length);
            existing.setPageCount(pageCount);
            existing.setChunkCount(0);
            existing.setStatus(needsAi == null ? "PROCESSING" : "NEEDS_AI");
            existing.setUploadedAt(OffsetDateTime.now());
            entity = documentRepository.save(existing);
        } else {
            entity = documentRepository.save(KnowledgeDocument.builder()
                    .title(title)
                    .fileName(fileName)
                    .category(category)
                    .cropCode(cropCode)
                    .storageBucket(bucket)
                    .storageKey(storageKey)
                    .storageEtag(storageEtag)
                    .fileSizeBytes(bytes.length)
                    .pageCount(pageCount)
                    .aiNote(needsAi)
                    .chunkCount(0)
                    .status(needsAi == null ? "PROCESSING" : "NEEDS_AI")
                    .uploadedBy(uploadedBy)
                    .uploadedAt(OffsetDateTime.now())
                    .build());
        }

        if (needsAi != null) {
            log.info("PDF '{}' (id={}) waits for the AI: {}", title, entity.getId(), needsAi);
            return KnowledgeDocumentDto.from(entity);
        }
        return embed(entity, pageDocs, throwOnEmbeddingError);
    }

    /** Puts the pages that the AI wrote in English into the search. */
    boolean indexReadPages(long id, List<Document> pages) {
        KnowledgeDocument entity = documentRepository.findById(id).orElse(null);
        if (entity == null) return true;
        jdbcTemplate.update("DELETE FROM vector_store WHERE metadata->>'document_id' = ?", String.valueOf(id));
        entity.setAiNote(null);
        embed(entity, pages, false);
        // The pages are paid for and saved, so a failed embedding is tried again instead of reading them once more.
        if ("INDEXED".equals(entity.getStatus())) return true;
        entity.setStatus("AI_QUEUED");
        entity.setAiNote("All pages are read. Preparing them for the search failed and is tried again.");
        documentRepository.save(entity);
        return false;
    }

    private KnowledgeDocumentDto embed(KnowledgeDocument entity, List<Document> pageDocs, boolean throwOnEmbeddingError) {
        String title = entity.getTitle();
        TokenTextSplitter splitter = TokenTextSplitter.builder().build();
        List<Document> rawChunks = splitter.apply(pageDocs);
        List<Document> chunks = new java.util.ArrayList<>(rawChunks.size());
        for (Document chunk : rawChunks) {
            String sanitized = sanitizeUtf8(chunk.getText());
            if (sanitized.isBlank()) {
                continue;
            }
            Map<String, Object> meta = new java.util.LinkedHashMap<>(chunk.getMetadata());
            meta.put("document_id", String.valueOf(entity.getId()));
            meta.put("title", title);
            meta.put("file_name", entity.getFileName());
            meta.put("category", entity.getCategory());
            if (entity.getCropCode() != null) {
                meta.put("crop_code", entity.getCropCode());
            }
            chunks.add(new Document(sanitized, meta));
        }

        VectorStore vectorStore = vectorStoreProvider.getIfAvailable();
        if (vectorStore != null) {
            try {
                for (int i = 0; i < chunks.size(); i += VECTOR_BATCH_SIZE) {
                    int end = Math.min(i + VECTOR_BATCH_SIZE, chunks.size());
                    vectorStore.add(chunks.subList(i, end));
                }
                entity.setChunkCount(chunks.size());
                entity.setStatus("INDEXED");
                log.info("Indexed PDF '{}' (id={}, pages={}, chunks={}) into pgvector via Ollama {}",
                        title, entity.getId(), pageDocs.size(), chunks.size(), aiProperties.getEmbeddingModel());
            } catch (Exception ex) {
                log.error("Failed to embed/index PDF '{}' into pgvector: {}", title, ex.getMessage());
                entity.setStatus("EMBEDDING_FAILED");
                documentRepository.save(entity);
                if (throwOnEmbeddingError) {
                    throw new ApiException(HttpStatus.BAD_GATEWAY,
                            "PDF stored, but embedding into pgvector failed (is Ollama running with nomic-embed-text?): "
                                    + ex.getMessage());
                }
            }
        } else {
            entity.setChunkCount(0);
            entity.setStatus("STORED_PENDING_AI");
            log.warn("VectorStore bean unavailable — stored PDF '{}' without vector embeddings", title);
        }

        return KnowledgeDocumentDto.from(documentRepository.save(entity));
    }

    /**
     * Semantic similarity search over PostgreSQL pgvector using Spring AI VectorStore.
     */
    public List<Document> searchRelevantChunks(String query) {
        VectorStore vectorStore = vectorStoreProvider.getIfAvailable();
        if (vectorStore == null || query == null || query.isBlank()) {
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
        Map<Long, Integer> read = new java.util.HashMap<>();
        jdbcTemplate.query("SELECT document_id, count(*) FROM ai_page_reads GROUP BY document_id", rs -> {
            read.put(rs.getLong(1), rs.getInt(2));
        });
        return documentRepository.findAllByOrderByUploadedAtDesc()
                .stream()
                .map(doc -> KnowledgeDocumentDto.from(doc, read.getOrDefault(doc.getId(), 0)))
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

    private List<Document> extractPdfPages(byte[] bytes, String fileName) {
        try {
            ByteArrayResource resource = new ByteArrayResource(bytes) {
                @Override
                public String getFilename() {
                    return fileName;
                }
            };
            PagePdfDocumentReader pdfReader = new PagePdfDocumentReader(
                    resource,
                    PdfDocumentReaderConfig.builder()
                            .withPagesPerDocument(1)
                            .build()
            );
            return pdfReader.read();
        } catch (Exception | StackOverflowError ex) {
            log.warn("Spring AI PagePdfDocumentReader failed on {} ({}) — falling back to Apache PDFBox PDFTextStripper",
                    fileName, ex.getClass().getSimpleName());
            return extractPdfPagesWithPdfBox(bytes, fileName);
        }
    }

    private List<Document> extractPdfPagesWithPdfBox(byte[] bytes, String fileName) {
        List<Document> docs = new java.util.ArrayList<>();
        try (PDDocument pdDoc = Loader.loadPDF(bytes)) {
            PDFTextStripper stripper = new PDFTextStripper();
            int totalPages = pdDoc.getNumberOfPages();
            for (int page = 1; page <= totalPages; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String text = stripper.getText(pdDoc);
                if (text != null && !text.isBlank()) {
                    docs.add(new Document(text.trim(), Map.of(
                            "page_number", page,
                            "file_name", fileName
                    )));
                }
            }
        } catch (Exception ex) {
            log.warn("PDFBox fallback extraction failed for {}: {}", fileName, ex.getMessage());
        }
        return docs;
    }

    private String sanitizeUtf8(String text) {
        if (text == null) {
            return "";
        }
        // PostgreSQL UTF-8 TEXT rejects NUL bytes (\u0000) found in some legacy PDFs
        return text.replace("\u0000", "").trim();
    }

    private boolean isPdfHeader(byte[] bytes) {
        return bytes != null && bytes.length >= 5
                && bytes[0] == '%'
                && bytes[1] == 'P'
                && bytes[2] == 'D'
                && bytes[3] == 'F'
                && bytes[4] == '-';
    }

    private String extractFileName(String objectKey) {
        int slash = objectKey.lastIndexOf('/');
        return slash >= 0 ? objectKey.substring(slash + 1) : objectKey;
    }

    private String humanizeTitle(String fileName) {
        String base = fileName.replaceFirst("(?i)\\.pdf$", "");
        return base.replace('_', ' ').replace('-', ' ').trim();
    }

    private String inferCategoryFromKey(String objectKey) {
        String lower = objectKey.toLowerCase(Locale.ROOT);
        if (lower.startsWith("weather/") || lower.contains("/weather/")) return "WEATHER";
        if (lower.startsWith("flood/") || lower.contains("/flood/")) return "FLOOD";
        if (lower.startsWith("marine/") || lower.contains("/marine/")) return "MARINE";
        if (lower.startsWith("health/") || lower.contains("/health/")) return "HEALTH";
        return "AGRICULTURE";
    }

    private String inferCropFromKey(String objectKey) {
        String upper = objectKey.toUpperCase(Locale.ROOT);
        for (String crop : KNOWN_CROPS) {
            if (upper.contains(crop)) {
                return crop;
            }
        }
        return null;
    }
}
