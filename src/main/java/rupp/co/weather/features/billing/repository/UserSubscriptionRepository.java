package rupp.co.weather.features.billing.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import rupp.co.weather.features.billing.domain.UserSubscription;

import java.util.Optional;

public interface UserSubscriptionRepository extends JpaRepository<UserSubscription, Long> {

    Optional<UserSubscription> findTopByUserIdAndStatusOrderByExpiresAtDesc(Long userId, String status);
}
