package rupp.co.weather.features.agriculture.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import rupp.co.weather.features.agriculture.domain.CropProfile;

import java.util.List;

public interface CropProfileRepository extends JpaRepository<CropProfile, String> {

    List<CropProfile> findAllByOrderByCodeAsc();
}
