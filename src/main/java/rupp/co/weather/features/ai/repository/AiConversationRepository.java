package rupp.co.weather.features.ai.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import rupp.co.weather.features.ai.domain.AiConversation;

import java.time.OffsetDateTime;
import java.util.List;

public interface AiConversationRepository extends JpaRepository<AiConversation, Long> {

    List<AiConversation> findTop20ByUserIdOrderByCreatedAtDesc(Long userId);

    long countByClientKeyAndCreatedAtAfter(String clientKey, OffsetDateTime since);
}
