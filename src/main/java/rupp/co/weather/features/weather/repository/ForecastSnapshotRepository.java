package rupp.co.weather.features.weather.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import rupp.co.weather.features.weather.domain.ForecastSnapshot;

public interface ForecastSnapshotRepository extends JpaRepository<ForecastSnapshot, String> {
}
