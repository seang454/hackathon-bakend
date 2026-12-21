package rupp.co.weather.features.notification.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import rupp.co.weather.features.notification.domain.NotificationLog;

import java.util.List;

public interface NotificationLogRepository extends JpaRepository<NotificationLog, Long> {

    List<NotificationLog> findTop50ByOrderBySentAtDesc();
}
