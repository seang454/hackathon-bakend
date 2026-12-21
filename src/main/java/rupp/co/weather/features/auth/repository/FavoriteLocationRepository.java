package rupp.co.weather.features.auth.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import rupp.co.weather.features.auth.domain.FavoriteLocation;

import java.util.List;
import java.util.Optional;

public interface FavoriteLocationRepository extends JpaRepository<FavoriteLocation, Long> {

    List<FavoriteLocation> findByUserIdOrderByCreatedAtDesc(Long userId);

    long countByUserId(Long userId);

    Optional<FavoriteLocation> findByIdAndUserId(Long id, Long userId);
}
