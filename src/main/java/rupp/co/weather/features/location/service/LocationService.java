package rupp.co.weather.features.location.service;

import lombok.RequiredArgsConstructor;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import rupp.co.weather.common.cleaning.DataCleaner;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.location.domain.LocationSyncReport;
import rupp.co.weather.features.location.domain.Village;
import rupp.co.weather.features.location.dto.CommuneDto;
import rupp.co.weather.features.location.dto.DistrictDto;
import rupp.co.weather.features.location.dto.LocationSearchResultDto;
import rupp.co.weather.features.location.dto.NearestLocationDto;
import rupp.co.weather.features.location.dto.ProvinceDto;
import rupp.co.weather.features.location.dto.VillageDto;
import rupp.co.weather.features.location.repository.CommuneRepository;
import rupp.co.weather.features.location.repository.DistrictRepository;
import rupp.co.weather.features.location.repository.LocationSyncReportRepository;
import rupp.co.weather.features.location.repository.ProvinceRepository;
import rupp.co.weather.features.location.repository.VillageRepository;

import java.util.ArrayList;
import java.util.List;

/**
 * Serves Cambodia's 4-level location hierarchy, Khmer/English search,
 * and Haversine nearest-location lookup from Caffeine cache / PostgreSQL.
 */
@Service
@RequiredArgsConstructor
public class LocationService {

    private static final double EARTH_RADIUS_KM = 6371.0;

    private final ProvinceRepository provinceRepository;
    private final DistrictRepository districtRepository;
    private final CommuneRepository communeRepository;
    private final VillageRepository villageRepository;
    private final LocationSyncReportRepository syncReportRepository;
    private final CacheManager cacheManager;

    @Cacheable("provinces")
    public List<ProvinceDto> getAllProvinces() {
        return provinceRepository.findAllByOrderByCodeAsc().stream()
                .map(ProvinceDto::from)
                .toList();
    }

    @Cacheable(value = "districtsByProvince", key = "#provinceCode")
    public List<DistrictDto> getDistrictsByProvince(String provinceCode) {
        return districtRepository.findByProvinceCodeOrderByCodeAsc(provinceCode).stream()
                .map(DistrictDto::from)
                .toList();
    }

    @Cacheable(value = "communesByDistrict", key = "#districtCode")
    public List<CommuneDto> getCommunesByDistrict(String districtCode) {
        return communeRepository.findByDistrictCodeOrderByCodeAsc(districtCode).stream()
                .map(CommuneDto::from)
                .toList();
    }

    @Cacheable(value = "villagesByCommune", key = "#communeCode")
    public List<VillageDto> getVillagesByCommune(String communeCode) {
        return villageRepository.findByCommuneCodeOrderByCodeAsc(communeCode).stream()
                .map(VillageDto::from)
                .toList();
    }

    @Cacheable(value = "locationByCode", key = "#code")
    public LocationSearchResultDto getByCode(String code) {
        String clean = DataCleaner.normalizeAdminCode(code);
        if (clean == null) {
            throw ApiException.badRequest("Invalid location code: " + code);
        }
        return switch (clean.length()) {
            case 2 -> provinceRepository.findById(clean)
                    .map(p -> new LocationSearchResultDto("province", p.getCode(), p.getCode(), p.getNameKh(), p.getNameEn(), p.getLat(), p.getLng()))
                    .orElseThrow(() -> ApiException.notFound("Province not found: " + clean));
            case 4 -> districtRepository.findById(clean)
                    .map(d -> new LocationSearchResultDto("district", d.getCode(), d.getProvinceCode(), d.getNameKh(), d.getNameEn(), d.getLat(), d.getLng()))
                    .orElseThrow(() -> ApiException.notFound("District not found: " + clean));
            case 6 -> communeRepository.findById(clean)
                    .map(c -> new LocationSearchResultDto("commune", c.getCode(), c.getProvinceCode(), c.getNameKh(), c.getNameEn(), c.getLat(), c.getLng()))
                    .orElseThrow(() -> ApiException.notFound("Commune not found: " + clean));
            case 8 -> villageRepository.findById(clean)
                    .map(v -> new LocationSearchResultDto("village", v.getCode(), v.getProvinceCode(), v.getNameKh(), v.getNameEn(), v.getLat(), v.getLng()))
                    .orElseThrow(() -> ApiException.notFound("Village not found: " + clean));
            default -> throw ApiException.badRequest("Location code must be 2, 4, 6, or 8 digits: " + code);
        };
    }

    public List<LocationSearchResultDto> search(String query, int limit) {
        String cleaned = DataCleaner.cleanText(query);
        if (cleaned == null) {
            return List.of();
        }
        int cappedLimit = Math.min(50, Math.max(1, limit));
        var page = PageRequest.of(0, cappedLimit);

        List<LocationSearchResultDto> results = new ArrayList<>();
        provinceRepository.search(cleaned, page).forEach(p ->
                results.add(new LocationSearchResultDto("province", p.getCode(), p.getCode(), p.getNameKh(), p.getNameEn(), p.getLat(), p.getLng())));
        districtRepository.search(cleaned, page).forEach(d ->
                results.add(new LocationSearchResultDto("district", d.getCode(), d.getProvinceCode(), d.getNameKh(), d.getNameEn(), d.getLat(), d.getLng())));
        communeRepository.search(cleaned, page).forEach(c ->
                results.add(new LocationSearchResultDto("commune", c.getCode(), c.getProvinceCode(), c.getNameKh(), c.getNameEn(), c.getLat(), c.getLng())));
        villageRepository.search(cleaned, page).forEach(v ->
                results.add(new LocationSearchResultDto("village", v.getCode(), v.getProvinceCode(), v.getNameKh(), v.getNameEn(), v.getLat(), v.getLng())));

        return results.stream().limit(cappedLimit).toList();
    }

    public NearestLocationDto findNearest(double lat, double lng) {
        if (DataCleaner.validateCoord(lat, DataCleaner.Axis.LAT) == null
                || DataCleaner.validateCoord(lng, DataCleaner.Axis.LNG) == null) {
            throw ApiException.badRequest("Coordinates must be within Cambodia bounds (lat 9.5..15.5, lng 101.5..108.5)");
        }

        List<Village> allVillages = getCachedVillages();
        Village best = null;
        double bestDist = Double.MAX_VALUE;
        for (Village v : allVillages) {
            if (v.getLat() == null || v.getLng() == null) continue;
            double d = haversineKm(lat, lng, v.getLat(), v.getLng());
            if (d < bestDist) {
                bestDist = d;
                best = v;
            }
        }
        if (best == null) {
            throw ApiException.serviceUnavailable("No locations synced yet — please wait for DataEF sync or trigger admin sync");
        }
        return new NearestLocationDto(
                "village",
                best.getCode(),
                best.getProvinceCode(),
                best.getDistrictCode(),
                best.getCommuneCode(),
                best.getNameKh(),
                best.getNameEn(),
                best.getLat(),
                best.getLng(),
                Math.round(bestDist * 100.0) / 100.0
        );
    }

    public LocationSyncReport getLatestSyncReport() {
        return syncReportRepository.findTopByOrderBySyncedAtDesc()
                .orElseThrow(() -> ApiException.notFound("No location sync report recorded yet"));
    }

    @SuppressWarnings("unchecked")
    private List<Village> getCachedVillages() {
        var cache = cacheManager.getCache("allVillages");
        if (cache != null) {
            List<Village> cached = cache.get("all", List.class);
            if (cached != null) {
                return cached;
            }
            List<Village> loaded = villageRepository.findAll();
            if (!loaded.isEmpty()) {
                cache.put("all", loaded);
            }
            return loaded;
        }
        return villageRepository.findAll();
    }

    private double haversineKm(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return EARTH_RADIUS_KM * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }
}
