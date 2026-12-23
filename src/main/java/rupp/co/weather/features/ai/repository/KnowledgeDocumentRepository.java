package rupp.co.weather.features.ai.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import rupp.co.weather.features.ai.domain.KnowledgeDocument;

import java.util.List;
import java.util.Optional;

public interface KnowledgeDocumentRepository extends JpaRepository<KnowledgeDocument, Long> {
    List<KnowledgeDocument> findAllByOrderByUploadedAtDesc();
    List<KnowledgeDocument> findByStorageBucket(String storageBucket);
    Optional<KnowledgeDocument> findByStorageBucketAndStorageKey(String storageBucket, String storageKey);
    Optional<KnowledgeDocument> findFirstByTitleIgnoreCase(String title);
}
