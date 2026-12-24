package rupp.co.weather.features.notification.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import rupp.co.weather.features.notification.domain.NotificationLog;

import java.util.List;

public interface NotificationLogRepository extends JpaRepository<NotificationLog, Long> {

    List<NotificationLog> findTop50ByOrderBySentAtDesc();

    @Query("""
            SELECT l FROM NotificationLog l
            WHERE l.userId = :userId AND l.eventType <> 'LEGACY'
            ORDER BY l.sentAt DESC
            """)
    List<NotificationLog> findRecentForUser(Long userId, Pageable page);
}
