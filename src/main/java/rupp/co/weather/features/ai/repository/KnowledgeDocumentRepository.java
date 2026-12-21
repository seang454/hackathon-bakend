package rupp.co.weather.features.ai.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import rupp.co.weather.features.ai.domain.KnowledgeDocument;

import java.util.List;

public interface KnowledgeDocumentRepository extends JpaRepository<KnowledgeDocument, Long> {
    List<KnowledgeDocument> findAllByOrderByUploadedAtDesc();
}
