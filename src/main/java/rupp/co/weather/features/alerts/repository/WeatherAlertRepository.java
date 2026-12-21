package rupp.co.weather.features.alerts.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import rupp.co.weather.features.alerts.domain.WeatherAlert;

import java.time.OffsetDateTime;
import java.util.List;

public interface WeatherAlertRepository extends JpaRepository<WeatherAlert, Long> {

    List<WeatherAlert> findTop50ByActiveTrueOrderByTriggeredAtDesc();

    List<WeatherAlert> findTop20ByLocationCodeAndActiveTrueOrderByTriggeredAtDesc(String locationCode);

    boolean existsByLocationCodeAndMetricAndTriggeredAtAfter(String locationCode, String metric, OffsetDateTime since);
}
