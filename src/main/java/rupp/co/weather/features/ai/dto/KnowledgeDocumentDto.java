package rupp.co.weather.features.ai.dto;

import rupp.co.weather.features.ai.domain.KnowledgeDocument;

import java.time.OffsetDateTime;

public record KnowledgeDocumentDto(
        Long id,
        String title,
        String fileName,
        String category,
        String cropCode,
        String storageBucket,
        String storageKey,
        long fileSizeBytes,
        int pageCount,
        int chunkCount,
        String status,
        String aiNote,
        /** Pages that the AI has looked at. Zero for documents with text of their own. */
        int aiPagesRead,
        OffsetDateTime uploadedAt
) {
    public static KnowledgeDocumentDto from(KnowledgeDocument doc) {
        return from(doc, 0);
    }

    public static KnowledgeDocumentDto from(KnowledgeDocument doc, int aiPagesRead) {
        return new KnowledgeDocumentDto(
                doc.getId(),
                doc.getTitle(),
                doc.getFileName(),
                doc.getCategory(),
                doc.getCropCode(),
                doc.getStorageBucket(),
                doc.getStorageKey(),
                doc.getFileSizeBytes(),
                doc.getPageCount(),
                doc.getChunkCount(),
                doc.getStatus(),
                doc.getAiNote(),
                aiPagesRead,
                doc.getUploadedAt()
        );
    }
}
