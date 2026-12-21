package rupp.co.weather.features.location.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import rupp.co.weather.features.location.domain.Commune;

import java.util.List;

public interface CommuneRepository extends JpaRepository<Commune, String> {

    List<Commune> findByDistrictCodeOrderByCodeAsc(String districtCode);

    @Query("""
            SELECT c FROM Commune c
            WHERE LOWER(c.nameEn) LIKE LOWER(CONCAT('%', :q, '%'))
               OR c.nameKh LIKE CONCAT('%', :q, '%')
            ORDER BY c.code ASC
            """)
    List<Commune> search(@Param("q") String q, Pageable pageable);
}
