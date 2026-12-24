package rupp.co.weather.features.notification.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import rupp.co.weather.features.notification.domain.NotificationSubscription;

import java.util.List;

public interface NotificationSubscriptionRepository extends JpaRepository<NotificationSubscription, Long> {

    List<NotificationSubscription> findByLocationCodeAndActiveTrue(String locationCode);

    List<NotificationSubscription> findByUserIdAndActiveTrueOrderByCreatedAtDesc(Long userId);

    List<NotificationSubscription> findByActiveTrueOrderByCreatedAtDesc();

    boolean existsByChannelAndTargetIgnoreCaseAndActiveTrueAndUserIdNot(String channel, String target, Long userId);
}
