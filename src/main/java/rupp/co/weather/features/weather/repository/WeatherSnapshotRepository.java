package rupp.co.weather.features.weather.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import rupp.co.weather.features.weather.domain.WeatherSnapshot;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

public interface WeatherSnapshotRepository extends JpaRepository<WeatherSnapshot, Long> {

    Optional<WeatherSnapshot> findTopByProvinceCodeOrderByFetchedAtDesc(String provinceCode);

    List<WeatherSnapshot> findByProvinceCodeAndFetchedAtAfterOrderByFetchedAtAsc(
            String provinceCode, OffsetDateTime after
    );

    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query(value = """
            DELETE FROM weather_snapshots WHERE id IN
            (SELECT id FROM weather_snapshots WHERE fetched_at < :cutoff ORDER BY fetched_at LIMIT 1000)
            """, nativeQuery = true)
    int deleteExpiredBatch(OffsetDateTime cutoff);
}
