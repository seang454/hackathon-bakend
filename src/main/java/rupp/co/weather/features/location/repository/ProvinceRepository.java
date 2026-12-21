package rupp.co.weather.features.location.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import rupp.co.weather.features.location.domain.Province;

import java.util.List;

public interface ProvinceRepository extends JpaRepository<Province, String> {

    List<Province> findAllByOrderByCodeAsc();

    @Query("""
            SELECT p FROM Province p
            WHERE LOWER(p.nameEn) LIKE LOWER(CONCAT('%', :q, '%'))
               OR p.nameKh LIKE CONCAT('%', :q, '%')
            ORDER BY p.code ASC
            """)
    List<Province> search(@Param("q") String q, Pageable pageable);
}
