package rupp.co.weather.features.location.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import rupp.co.weather.features.location.domain.Village;

import java.util.List;

public interface VillageRepository extends JpaRepository<Village, String> {

    List<Village> findByCommuneCodeOrderByCodeAsc(String communeCode);

    /** Exact names only, in small letters. */
    @Query("SELECT v FROM Village v WHERE LOWER(v.nameEn) IN :names OR v.nameKh IN :names ORDER BY v.code ASC")
    List<Village> findByAnyName(@Param("names") java.util.Collection<String> names);

    @Query("""
            SELECT v FROM Village v
            WHERE LOWER(v.nameEn) LIKE LOWER(CONCAT('%', :q, '%'))
               OR v.nameKh LIKE CONCAT('%', :q, '%')
            ORDER BY v.code ASC
            """)
    List<Village> search(@Param("q") String q, Pageable pageable);
}
