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
        OffsetDateTime uploadedAt
) {
    public static KnowledgeDocumentDto from(KnowledgeDocument doc) {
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
                doc.getUploadedAt()
        );
    }
}
