package rupp.co.weather.features.billing.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import rupp.co.weather.features.billing.domain.UserSubscription;

import java.util.Optional;

public interface UserSubscriptionRepository extends JpaRepository<UserSubscription, Long> {

    @Query(value = """
            SELECT s.* FROM user_subscriptions s JOIN subscription_plans p ON p.code = s.plan_code
            WHERE s.user_id = :userId AND s.status = 'ACTIVE' AND s.expires_at > now()
            ORDER BY p.price_usd DESC, s.expires_at DESC LIMIT 1
            """, nativeQuery = true)
    Optional<UserSubscription> findBest(@Param("userId") Long userId);

    Optional<UserSubscription> findTopByUserIdAndPlanCodeAndStatusOrderByExpiresAtDesc(Long userId, String planCode, String status);

    /** Two payments of one user must be added one after the other, or both would start on the same day. */
    @Query(value = "SELECT id FROM users WHERE id = :userId FOR UPDATE", nativeQuery = true)
    Long lockUser(@Param("userId") Long userId);
}
