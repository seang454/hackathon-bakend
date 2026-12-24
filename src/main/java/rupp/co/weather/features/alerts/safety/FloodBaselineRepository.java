package rupp.co.weather.features.alerts.safety;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface FloodBaselineRepository extends JpaRepository<FloodBaseline, Long> {

    Optional<FloodBaseline> findByLocationCodeAndCalendarMonthAndValidatedAtIsNotNull(String locationCode, Integer calendarMonth);
}
