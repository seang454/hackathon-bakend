package rupp.co.weather.features.ai.repository;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import rupp.co.weather.features.ai.domain.AiConversation;

import java.time.OffsetDateTime;
import java.util.List;

public interface AiConversationRepository extends JpaRepository<AiConversation, Long> {

    /** What the person asked on the website. Questions that came through their API key are not part of their chats. */
    @Query("SELECT c FROM AiConversation c WHERE c.userId = :userId AND (c.clientKey IS NULL OR c.clientKey NOT LIKE 'api:%') ORDER BY c.createdAt DESC")
    List<AiConversation> ownChats(Long userId, Limit limit);

    long countByClientKeyAndCreatedAtAfter(String clientKey, OffsetDateTime since);
}
