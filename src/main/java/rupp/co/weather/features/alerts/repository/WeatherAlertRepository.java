package rupp.co.weather.features.alerts.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import rupp.co.weather.features.alerts.domain.WeatherAlert;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import java.util.List;

public interface WeatherAlertRepository extends JpaRepository<WeatherAlert, Long> {

    @Query("""
            SELECT a FROM WeatherAlert a LEFT JOIN AlertRule r ON r.id = a.ruleId
            WHERE a.active = true AND a.triggeredAt > :since
              AND (a.ruleId IS NULL OR (r.active = true AND (r.userId IS NULL OR r.userId = :userId)))
              AND (:code IS NULL OR a.locationCode = :code)
              AND (a.metric NOT IN ('AGRI_IRRIGATE','AGRI_SPRAY','AGRI_DRYING','MORNING_BRIEFING') OR :userId IS NOT NULL)
            ORDER BY a.triggeredAt DESC
            """)
    List<WeatherAlert> visibleAlerts(Long userId, String code, java.time.OffsetDateTime since, Pageable page);
}
