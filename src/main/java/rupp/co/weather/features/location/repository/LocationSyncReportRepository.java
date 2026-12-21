package rupp.co.weather.features.location.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import rupp.co.weather.features.location.domain.LocationSyncReport;

import java.util.Optional;

public interface LocationSyncReportRepository extends JpaRepository<LocationSyncReport, Long> {

    Optional<LocationSyncReport> findTopByOrderBySyncedAtDesc();
}
