package rupp.co.weather.features.weather.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import rupp.co.weather.features.weather.domain.AqiSnapshot;

import java.time.OffsetDateTime;
import java.util.Optional;

public interface AqiSnapshotRepository extends JpaRepository<AqiSnapshot, Long> {

    Optional<AqiSnapshot> findTopByProvinceCodeOrderByFetchedAtDesc(String provinceCode);

    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query(value = """
            DELETE FROM aqi_snapshots WHERE id IN
            (SELECT id FROM aqi_snapshots WHERE fetched_at < :cutoff ORDER BY fetched_at LIMIT 1000)
            """, nativeQuery = true)
    int deleteExpiredBatch(OffsetDateTime cutoff);
}
