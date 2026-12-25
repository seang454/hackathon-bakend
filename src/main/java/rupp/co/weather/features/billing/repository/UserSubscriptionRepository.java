package rupp.co.weather.features.billing.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import rupp.co.weather.features.billing.domain.UserSubscription;

import java.util.Optional;

public interface UserSubscriptionRepository extends JpaRepository<UserSubscription, Long> {

    Optional<UserSubscription> findTopByUserIdAndStatusOrderByExpiresAtDesc(Long userId, String status);

    Optional<UserSubscription> findTopByUserIdAndPlanCodeAndStatusOrderByExpiresAtDesc(Long userId, String planCode, String status);

    /** Two payments of one user must be added one after the other, or both would start on the same day. */
    @Query(value = "SELECT id FROM users WHERE id = :userId FOR UPDATE", nativeQuery = true)
    Long lockUser(@Param("userId") Long userId);
}
