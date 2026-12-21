package rupp.co.weather.features.location.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import rupp.co.weather.features.location.domain.District;

import java.util.List;

public interface DistrictRepository extends JpaRepository<District, String> {

    List<District> findByProvinceCodeOrderByCodeAsc(String provinceCode);

    @Query("""
            SELECT d FROM District d
            WHERE LOWER(d.nameEn) LIKE LOWER(CONCAT('%', :q, '%'))
               OR d.nameKh LIKE CONCAT('%', :q, '%')
            ORDER BY d.code ASC
            """)
    List<District> search(@Param("q") String q, Pageable pageable);
}
