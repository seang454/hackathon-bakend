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

    void deleteByFetchedAtBefore(OffsetDateTime cutoff);
}
