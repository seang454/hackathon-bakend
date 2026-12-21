package rupp.co.weather.features.alerts.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import rupp.co.weather.features.alerts.domain.AlertRule;

import java.util.List;

public interface AlertRuleRepository extends JpaRepository<AlertRule, Long> {

    List<AlertRule> findByActiveTrueOrderByIdAsc();

    @Query("""
            SELECT r FROM AlertRule r
            WHERE r.active = true AND (r.userId IS NULL OR r.userId = :userId)
            ORDER BY r.id ASC
            """)
    List<AlertRule> findVisibleForUser(@Param("userId") Long userId);
}
