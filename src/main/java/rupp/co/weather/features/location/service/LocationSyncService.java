package rupp.co.weather.features.location.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import rupp.co.weather.common.cleaning.DataCleaner;
import rupp.co.weather.common.cleaning.DataQualityReport;
import rupp.co.weather.features.location.client.DataEfLocationClient;
import rupp.co.weather.features.location.config.DataEfLocationProperties;
import rupp.co.weather.features.location.domain.Commune;
import rupp.co.weather.features.location.domain.District;
import rupp.co.weather.features.location.domain.LocationSyncReport;
import rupp.co.weather.features.location.domain.Province;
import rupp.co.weather.features.location.domain.Village;
import rupp.co.weather.features.location.repository.LocationSyncReportRepository;
import tools.jackson.databind.JsonNode;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Fetches Cambodia's 2025 hierarchy & coordinates from DataEF, cleans & validates them,
 * computes missing parent centroids, and persists them into PostgreSQL.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LocationSyncService {

    private static final Map<String, String> WEATHER_API_PROVINCE_BY_CODE = Map.ofEntries(
            Map.entry("01", "Banteay Meanchey"),
            Map.entry("02", "Battambang"),
            Map.entry("03", "Kampong Cham"),
            Map.entry("04", "Kampong Chhnang"),
            Map.entry("05", "Kampong Speu"),
            Map.entry("06", "Kampong Thom"),
            Map.entry("07", "Kampot"),
            Map.entry("08", "Kandal"),
            Map.entry("09", "Koh Kong"),
            Map.entry("10", "Kratie"),
            Map.entry("11", "Mondulkiri"),
            Map.entry("12", "Phnom Penh"),
            Map.entry("13", "Preah Vihear"),
            Map.entry("14", "Prey Veng"),
            Map.entry("15", "Pursat"),
            Map.entry("16", "Ratanakiri"),
            Map.entry("17", "Siem Reap"),
            Map.entry("18", "Sihanoukville"),
            Map.entry("19", "Strung Treng"), // DataEF realtime API spelling
            Map.entry("20", "Svay Rieng"),
            Map.entry("21", "Takeo"),
            Map.entry("22", "Oddar Meanchey"),
            Map.entry("23", "Kep"),
            Map.entry("24", "Pailin"),
            Map.entry("25", "Tboung Khmum")
    );

    private final DataEfLocationClient client;
    private final DataEfLocationProperties properties;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final LocationSyncReportRepository reportRepository;
    private final CacheManager cacheManager;

    private final AtomicBoolean syncing = new AtomicBoolean(false);

    @Async
    public void syncFromDataEfAsync() {
        syncFromDataEf();
    }

    public LocationSyncReport syncFromDataEf() {
        if (!syncing.compareAndSet(false, true)) {
            log.info("Location sync already in progress — skipping duplicate trigger.");
            return reportRepository.findTopByOrderBySyncedAtDesc().orElse(null);
        }

        long startMs = System.currentTimeMillis();
        try {
            DataEfLocationProperties.Datasets ds = properties.getDatasets();
            List<JsonNode> rawProvinces = client.fetchAllPages(ds.getProvinces(), "Provinces");
            List<JsonNode> rawDistricts = client.fetchAllPages(ds.getDistricts(), "Districts");
            List<JsonNode> rawCommunes = client.fetchAllPages(ds.getCommunes(), "Communes");
            List<JsonNode> rawVillages = client.fetchAllPages(ds.getVillages(), "Villages");

            CoordResult coordResult = fetchAndCleanCoordinates(ds.getProvinceCoords());

            int[] duplicatesSkipped = {0};
            Map<String, Province> provinceMap = cleanProvinces(rawProvinces, coordResult.coords(), duplicatesSkipped);
            Map<String, District> districtMap = cleanDistricts(rawDistricts, coordResult.coords(), duplicatesSkipped);
            Map<String, Commune> communeMap = cleanCommunes(rawCommunes, coordResult.coords(), duplicatesSkipped);
            Map<String, Village> villageMap = cleanVillages(rawVillages, coordResult.coords(), duplicatesSkipped);

            int orphanCommunes = countOrphanVillages(villageMap, communeMap.keySet());
            int centroidsComputed = computeCentroidFallbacks(provinceMap, districtMap, communeMap, villageMap);

            saveAllClean(
                    List.copyOf(provinceMap.values()),
                    List.copyOf(districtMap.values()),
                    List.copyOf(communeMap.values()),
                    List.copyOf(villageMap.values())
            );
            evictLocationCaches();

            long durationMs = System.currentTimeMillis() - startMs;
            DataQualityReport quality = DataQualityReport.builder()
                    .provincesSaved(provinceMap.size())
                    .districtsSaved(districtMap.size())
                    .communesSaved(communeMap.size())
                    .villagesSaved(villageMap.size())
                    .duplicatesSkipped(duplicatesSkipped[0])
                    .outOfBoundsRejected(coordResult.outOfBoundsRejected())
                    .orphanCommuneVillages(orphanCommunes)
                    .centroidsComputed(centroidsComputed)
                    .durationMs(durationMs)
                    .build();

            LocationSyncReport report = reportRepository.save(LocationSyncReport.builder()
                    .syncedAt(OffsetDateTime.now())
                    .status("SUCCESS")
                    .provincesSaved(quality.provincesSaved())
                    .districtsSaved(quality.districtsSaved())
                    .communesSaved(quality.communesSaved())
                    .villagesSaved(quality.villagesSaved())
                    .duplicatesSkipped(quality.duplicatesSkipped())
                    .outOfBoundsRejected(quality.outOfBoundsRejected())
                    .orphanCommuneVillages(quality.orphanCommuneVillages())
                    .centroidsComputed(quality.centroidsComputed())
                    .durationMs(quality.durationMs())
                    .build());

            log.info("DataEF location sync complete in {} ms: {} provinces, {} districts, {} communes, {} villages (dupes={}, rejectedCoords={}, centroids={}, orphans={})",
                    durationMs, quality.provincesSaved(), quality.districtsSaved(),
                    quality.communesSaved(), quality.villagesSaved(),
                    quality.duplicatesSkipped(), quality.outOfBoundsRejected(),
                    quality.centroidsComputed(), quality.orphanCommuneVillages());
            return report;
        } catch (Exception ex) {
            long durationMs = System.currentTimeMillis() - startMs;
            log.error("DataEF location sync failed after {} ms: {}", durationMs, ex.getMessage(), ex);
            return reportRepository.save(LocationSyncReport.builder()
                    .syncedAt(OffsetDateTime.now())
                    .status("FAILED")
                    .durationMs(durationMs)
                    .errorMessage(ex.getMessage())
                    .build());
        } finally {
            syncing.set(false);
        }
    }

    private void saveAllClean(
            List<Province> provinces,
            List<District> districts,
            List<Commune> communes,
            List<Village> villages
    ) {
        transactionTemplate.executeWithoutResult(status -> {
            jdbcTemplate.batchUpdate("""
                    INSERT INTO provinces (code, name_kh, name_en, weather_api_province, lat, lng, coord_source)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (code) DO UPDATE SET
                        name_kh = EXCLUDED.name_kh,
                        name_en = EXCLUDED.name_en,
                        weather_api_province = EXCLUDED.weather_api_province,
                        lat = CASE WHEN EXCLUDED.lat IS NULL OR EXCLUDED.lng IS NULL THEN provinces.lat ELSE EXCLUDED.lat END,
                        lng = CASE WHEN EXCLUDED.lat IS NULL OR EXCLUDED.lng IS NULL THEN provinces.lng ELSE EXCLUDED.lng END,
                        coord_source = CASE WHEN EXCLUDED.lat IS NULL OR EXCLUDED.lng IS NULL THEN provinces.coord_source ELSE EXCLUDED.coord_source END
                    """, provinces, 500, (ps, p) -> {
                ps.setString(1, p.getCode());
                ps.setString(2, p.getNameKh());
                ps.setString(3, p.getNameEn());
                ps.setString(4, p.getWeatherApiProvince());
                ps.setObject(5, p.getLat());
                ps.setObject(6, p.getLng());
                ps.setString(7, p.getCoordSource());
            });

            jdbcTemplate.batchUpdate("""
                    INSERT INTO districts (code, province_code, name_kh, name_en, lat, lng, coord_source)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (code) DO UPDATE SET
                        province_code = EXCLUDED.province_code,
                        name_kh = EXCLUDED.name_kh,
                        name_en = EXCLUDED.name_en,
                        lat = CASE WHEN EXCLUDED.lat IS NULL OR EXCLUDED.lng IS NULL THEN districts.lat ELSE EXCLUDED.lat END,
                        lng = CASE WHEN EXCLUDED.lat IS NULL OR EXCLUDED.lng IS NULL THEN districts.lng ELSE EXCLUDED.lng END,
                        coord_source = CASE WHEN EXCLUDED.lat IS NULL OR EXCLUDED.lng IS NULL THEN districts.coord_source ELSE EXCLUDED.coord_source END
                    """, districts, 500, (ps, d) -> {
                ps.setString(1, d.getCode());
                ps.setString(2, d.getProvinceCode());
                ps.setString(3, d.getNameKh());
                ps.setString(4, d.getNameEn());
                ps.setObject(5, d.getLat());
                ps.setObject(6, d.getLng());
                ps.setString(7, d.getCoordSource());
            });

            jdbcTemplate.batchUpdate("""
                    INSERT INTO communes (code, province_code, district_code, name_kh, name_en, lat, lng, coord_source)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (code) DO UPDATE SET
                        province_code = EXCLUDED.province_code,
                        district_code = EXCLUDED.district_code,
                        name_kh = EXCLUDED.name_kh,
                        name_en = EXCLUDED.name_en,
                        lat = CASE WHEN EXCLUDED.lat IS NULL OR EXCLUDED.lng IS NULL THEN communes.lat ELSE EXCLUDED.lat END,
                        lng = CASE WHEN EXCLUDED.lat IS NULL OR EXCLUDED.lng IS NULL THEN communes.lng ELSE EXCLUDED.lng END,
                        coord_source = CASE WHEN EXCLUDED.lat IS NULL OR EXCLUDED.lng IS NULL THEN communes.coord_source ELSE EXCLUDED.coord_source END
                    """, communes, 500, (ps, c) -> {
                ps.setString(1, c.getCode());
                ps.setString(2, c.getProvinceCode());
                ps.setString(3, c.getDistrictCode());
                ps.setString(4, c.getNameKh());
                ps.setString(5, c.getNameEn());
                ps.setObject(6, c.getLat());
                ps.setObject(7, c.getLng());
                ps.setString(8, c.getCoordSource());
            });

            jdbcTemplate.batchUpdate("""
                    INSERT INTO villages (code, province_code, district_code, commune_code, name_kh, name_en, lat, lng, coord_source)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (code) DO UPDATE SET
                        province_code = EXCLUDED.province_code,
                        district_code = EXCLUDED.district_code,
                        commune_code = EXCLUDED.commune_code,
                        name_kh = EXCLUDED.name_kh,
                        name_en = EXCLUDED.name_en,
                        lat = CASE WHEN EXCLUDED.lat IS NULL OR EXCLUDED.lng IS NULL THEN villages.lat ELSE EXCLUDED.lat END,
                        lng = CASE WHEN EXCLUDED.lat IS NULL OR EXCLUDED.lng IS NULL THEN villages.lng ELSE EXCLUDED.lng END,
                        coord_source = CASE WHEN EXCLUDED.lat IS NULL OR EXCLUDED.lng IS NULL THEN villages.coord_source ELSE EXCLUDED.coord_source END
                    """, villages, 1000, (ps, v) -> {
                ps.setString(1, v.getCode());
                ps.setString(2, v.getProvinceCode());
                ps.setString(3, v.getDistrictCode());
                ps.setString(4, v.getCommuneCode());
                ps.setString(5, v.getNameKh());
                ps.setString(6, v.getNameEn());
                ps.setObject(7, v.getLat());
                ps.setObject(8, v.getLng());
                ps.setString(9, v.getCoordSource());
            });
        });
    }

    private CoordResult fetchAndCleanCoordinates(Map<String, String> provinceCoordIds) {
        Map<String, double[]> coords = new HashMap<>();
        int outOfBoundsRejected = 0;

        for (Map.Entry<String, String> entry : provinceCoordIds.entrySet()) {
            List<JsonNode> rows = client.fetchAllPages(entry.getValue(), "Coords-" + entry.getKey());
            for (JsonNode row : rows) {
                String code = DataCleaner.normalizeAdminCode(
                        getField(row, "zip code", "zip_code", "code")
                );
                Object rawLat = getField(row, "latitude", "lat");
                Object rawLng = getField(row, "longtitude", "longitude", "lng", "lon");
                Double lat = DataCleaner.parseCoordinate(rawLat, DataCleaner.Axis.LAT);
                Double lng = DataCleaner.parseCoordinate(rawLng, DataCleaner.Axis.LNG);

                if (code != null && (rawLat != null || rawLng != null) && (lat == null || lng == null)) {
                    outOfBoundsRejected++;
                }
                if (code != null && lat != null && lng != null) {
                    coords.putIfAbsent(code, new double[]{lat, lng});
                }
            }
        }
        return new CoordResult(coords, outOfBoundsRejected);
    }

    private Map<String, Province> cleanProvinces(
            List<JsonNode> rows, Map<String, double[]> coords, int[] dupes
    ) {
        Map<String, Province> map = new LinkedHashMap<>();
        for (JsonNode row : rows) {
            String code = DataCleaner.padCode(textField(row, "province_code"), 2);
            if (code == null) continue;
            if (map.containsKey(code)) {
                dupes[0]++;
                continue;
            }
            String nameEn = nonEmpty(DataCleaner.cleanText(textField(row, "province_en")), code);
            String nameKh = nonEmpty(DataCleaner.cleanText(textField(row, "province_kh")), nameEn);
            double[] c = coords.get(code);
            map.put(code, Province.builder()
                    .code(code)
                    .nameKh(nameKh)
                    .nameEn(nameEn)
                    .weatherApiProvince(WEATHER_API_PROVINCE_BY_CODE.getOrDefault(code, nameEn))
                    .lat(c != null ? c[0] : null)
                    .lng(c != null ? c[1] : null)
                    .coordSource(c != null ? "exact" : null)
                    .build());
        }
        return map;
    }

    private Map<String, District> cleanDistricts(
            List<JsonNode> rows, Map<String, double[]> coords, int[] dupes
    ) {
        Map<String, District> map = new LinkedHashMap<>();
        for (JsonNode row : rows) {
            String code = DataCleaner.padCode(textField(row, "district_code"), 4);
            String provinceCode = DataCleaner.padCode(textField(row, "province_code"), 2);
            if (code == null || provinceCode == null) continue;
            if (map.containsKey(code)) {
                dupes[0]++;
                continue;
            }
            String nameEn = nonEmpty(DataCleaner.cleanText(textField(row, "district_en")), code);
            String nameKh = nonEmpty(DataCleaner.cleanText(textField(row, "district_kh")), nameEn);
            double[] c = coords.get(code);
            map.put(code, District.builder()
                    .code(code)
                    .provinceCode(provinceCode)
                    .nameKh(nameKh)
                    .nameEn(nameEn)
                    .lat(c != null ? c[0] : null)
                    .lng(c != null ? c[1] : null)
                    .coordSource(c != null ? "exact" : null)
                    .build());
        }
        return map;
    }

    private Map<String, Commune> cleanCommunes(
            List<JsonNode> rows, Map<String, double[]> coords, int[] dupes
    ) {
        Map<String, Commune> map = new LinkedHashMap<>();
        for (JsonNode row : rows) {
            String code = DataCleaner.padCode(textField(row, "commune_code"), 6);
            String provinceCode = DataCleaner.padCode(textField(row, "province_code"), 2);
            String districtCode = DataCleaner.padCode(textField(row, "district_code"), 4);
            if (code == null || provinceCode == null || districtCode == null) continue;
            if (map.containsKey(code)) {
                dupes[0]++;
                continue;
            }
            String nameEn = nonEmpty(DataCleaner.cleanText(textField(row, "commune_en")), code);
            String nameKh = nonEmpty(DataCleaner.cleanText(textField(row, "commune_kh")), nameEn);
            double[] c = coords.get(code);
            map.put(code, Commune.builder()
                    .code(code)
                    .provinceCode(provinceCode)
                    .districtCode(districtCode)
                    .nameKh(nameKh)
                    .nameEn(nameEn)
                    .lat(c != null ? c[0] : null)
                    .lng(c != null ? c[1] : null)
                    .coordSource(c != null ? "exact" : null)
                    .build());
        }
        return map;
    }

    private Map<String, Village> cleanVillages(
            List<JsonNode> rows, Map<String, double[]> coords, int[] dupes
    ) {
        Map<String, Village> map = new LinkedHashMap<>();
        for (JsonNode row : rows) {
            String code = DataCleaner.padCode(textField(row, "village_code"), 8);
            String provinceCode = DataCleaner.padCode(textField(row, "province_code"), 2);
            String districtCode = DataCleaner.padCode(textField(row, "district_code"), 4);
            String communeCode = DataCleaner.padCode(textField(row, "commune_code"), 6);
            if (code == null || provinceCode == null || districtCode == null || communeCode == null) continue;
            if (map.containsKey(code)) {
                dupes[0]++;
                continue;
            }
            String nameEn = nonEmpty(DataCleaner.cleanText(textField(row, "village_en")), code);
            String nameKh = nonEmpty(DataCleaner.cleanText(textField(row, "village_kh")), nameEn);
            double[] c = coords.get(code);
            map.put(code, Village.builder()
                    .code(code)
                    .provinceCode(provinceCode)
                    .districtCode(districtCode)
                    .communeCode(communeCode)
                    .nameKh(nameKh)
                    .nameEn(nameEn)
                    .lat(c != null ? c[0] : null)
                    .lng(c != null ? c[1] : null)
                    .coordSource(c != null ? "exact" : null)
                    .build());
        }
        return map;
    }

    private int countOrphanVillages(Map<String, Village> villages, Set<String> communeCodes) {
        Set<String> missingCommunes = new HashSet<>();
        int count = 0;
        for (Village v : villages.values()) {
            if (!communeCodes.contains(v.getCommuneCode())) {
                count++;
                missingCommunes.add(v.getCommuneCode());
            }
        }
        if (count > 0) {
            log.warn("Detected {} villages referencing missing commune codes: {}", count, missingCommunes);
        }
        return count;
    }

    private int computeCentroidFallbacks(
            Map<String, Province> provinces,
            Map<String, District> districts,
            Map<String, Commune> communes,
            Map<String, Village> villages
    ) {
        int computed = 0;

        Map<String, List<double[]>> villagesByCommune = new HashMap<>();
        for (Village v : villages.values()) {
            if (v.getLat() != null && v.getLng() != null) {
                villagesByCommune.computeIfAbsent(v.getCommuneCode(), k -> new ArrayList<>())
                        .add(new double[]{v.getLat(), v.getLng()});
            }
        }
        for (Commune c : communes.values()) {
            if (c.getLat() == null || c.getLng() == null) {
                double[] avg = average(villagesByCommune.get(c.getCode()));
                if (avg != null) {
                    c.setLat(avg[0]);
                    c.setLng(avg[1]);
                    c.setCoordSource("centroid");
                    computed++;
                }
            }
        }

        Map<String, List<double[]>> communesByDistrict = new HashMap<>();
        for (Commune c : communes.values()) {
            if (c.getLat() != null && c.getLng() != null) {
                communesByDistrict.computeIfAbsent(c.getDistrictCode(), k -> new ArrayList<>())
                        .add(new double[]{c.getLat(), c.getLng()});
            }
        }
        for (District d : districts.values()) {
            if (d.getLat() == null || d.getLng() == null) {
                double[] avg = average(communesByDistrict.get(d.getCode()));
                if (avg != null) {
                    d.setLat(avg[0]);
                    d.setLng(avg[1]);
                    d.setCoordSource("centroid");
                    computed++;
                }
            }
        }

        Map<String, List<double[]>> districtsByProvince = new HashMap<>();
        for (District d : districts.values()) {
            if (d.getLat() != null && d.getLng() != null) {
                districtsByProvince.computeIfAbsent(d.getProvinceCode(), k -> new ArrayList<>())
                        .add(new double[]{d.getLat(), d.getLng()});
            }
        }
        for (Province p : provinces.values()) {
            if (p.getLat() == null || p.getLng() == null) {
                double[] avg = average(districtsByProvince.get(p.getCode()));
                if (avg != null) {
                    p.setLat(avg[0]);
                    p.setLng(avg[1]);
                    p.setCoordSource("centroid");
                    computed++;
                }
            }
        }

        // Second pass: any village without exact coords inherits its commune or district centroid
        for (Village v : villages.values()) {
            if (v.getLat() == null || v.getLng() == null) {
                Commune c = communes.get(v.getCommuneCode());
                if (c != null && c.getLat() != null && c.getLng() != null) {
                    v.setLat(c.getLat());
                    v.setLng(c.getLng());
                    v.setCoordSource("commune_fallback");
                    computed++;
                } else {
                    District d = districts.get(v.getDistrictCode());
                    if (d != null && d.getLat() != null && d.getLng() != null) {
                        v.setLat(d.getLat());
                        v.setLng(d.getLng());
                        v.setCoordSource("district_fallback");
                        computed++;
                    }
                }
            }
        }
        return computed;
    }

    private double[] average(List<double[]> points) {
        if (points == null || points.isEmpty()) {
            return null;
        }
        double sumLat = 0;
        double sumLng = 0;
        for (double[] p : points) {
            sumLat += p[0];
            sumLng += p[1];
        }
        return new double[]{
                DataCleaner.round6(sumLat / points.size()),
                DataCleaner.round6(sumLng / points.size())
        };
    }

    private void evictLocationCaches() {
        for (String name : List.of("provinces", "districtsByProvince", "communesByDistrict", "villagesByCommune", "allVillages", "locationByCode")) {
            var cache = cacheManager.getCache(name);
            if (cache != null) {
                cache.clear();
            }
        }
    }

    private Object getField(JsonNode row, String... candidates) {
        for (String c : candidates) {
            if (row.has(c) && !row.get(c).isNull()) {
                return row.get(c).asString();
            }
        }
        var names = row.propertyNames();
        for (String prop : names) {
            String lower = prop.toLowerCase().trim();
            for (String c : candidates) {
                if (lower.equals(c.toLowerCase()) && !row.get(prop).isNull()) {
                    return row.get(prop).asString();
                }
            }
        }
        return null;
    }

    private String textField(JsonNode row, String field) {
        if (row.has(field) && !row.get(field).isNull()) {
            return row.get(field).asString();
        }
        return null;
    }

    private String nonEmpty(String value, String fallback) {
        return value != null ? value : fallback;
    }

    private record CoordResult(Map<String, double[]> coords, int outOfBoundsRejected) {
    }
}
