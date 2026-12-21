package rupp.co.weather.features.weather.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import rupp.co.weather.features.weather.domain.UvSnapshot;

import java.time.OffsetDateTime;
import java.util.Optional;

public interface UvSnapshotRepository extends JpaRepository<UvSnapshot, Long> {

    Optional<UvSnapshot> findTopByProvinceCodeOrderByFetchedAtDesc(String provinceCode);

    void deleteByFetchedAtBefore(OffsetDateTime cutoff);
}
