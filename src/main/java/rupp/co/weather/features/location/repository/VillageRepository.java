package rupp.co.weather.features.location.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import rupp.co.weather.features.location.domain.Village;
import rupp.co.weather.features.location.dto.LocationSearchResultDto;

import java.util.List;

public interface VillageRepository extends JpaRepository<Village, String> {

    List<Village> findByCommuneCodeOrderByCodeAsc(String communeCode);

    /** All villages without the entity around them, because the AI chat keeps them in memory. */
    @Query("""
            SELECT new rupp.co.weather.features.location.dto.LocationSearchResultDto(
                'village', v.code, v.provinceCode, v.nameKh, v.nameEn, v.lat, v.lng)
            FROM Village v ORDER BY v.code ASC
            """)
    List<LocationSearchResultDto> findAllPlaces();

    @Query("""
            SELECT v FROM Village v
            WHERE LOWER(v.nameEn) LIKE LOWER(CONCAT('%', :q, '%'))
               OR v.nameKh LIKE CONCAT('%', :q, '%')
            ORDER BY v.code ASC
            """)
    List<Village> search(@Param("q") String q, Pageable pageable);
}
