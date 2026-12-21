package rupp.co.weather.features.weather.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import rupp.co.weather.features.weather.domain.AqiSnapshot;

import java.time.OffsetDateTime;
import java.util.Optional;

public interface AqiSnapshotRepository extends JpaRepository<AqiSnapshot, Long> {

    Optional<AqiSnapshot> findTopByProvinceCodeOrderByFetchedAtDesc(String provinceCode);

    void deleteByFetchedAtBefore(OffsetDateTime cutoff);
}
