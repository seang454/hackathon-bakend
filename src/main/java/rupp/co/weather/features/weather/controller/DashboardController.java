package rupp.co.weather.features.weather.controller;

import lombok.RequiredArgsConstructor;
import rupp.co.weather.common.exceptions.ApiException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/weather/dashboard")
@RequiredArgsConstructor
public class DashboardController {
    private final JdbcClient db;
    private final ObjectMapper mapper;

    // Public administrative names only. A single download supports offline filtering
    // and avoids one parent lookup per search result.
    @GetMapping("/places")
    public ResponseEntity<List<Map<String, Object>>> places() {
        var rows = db.sql("""
                select c.code, c.name_en en, c.name_kh kh, c.lat, c.lng lon,
                       d.name_en district_en, d.name_kh district_kh,
                       p.name_en province_en, p.name_kh province_kh
                from communes c join districts d on d.code=c.district_code
                join provinces p on p.code=c.province_code order by c.code
                """).query().listOfRows();
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofHours(6))).body(rows);
    }

    @GetMapping("/readings")
    public List<Map<String, Object>> readings() {
        return db.sql("""
                select w.province_code code, w.temp_c, w.feelslike_c, w.humidity,
                       w.precip_mm, w.wind_kph, w.gust_kph, w.wind_dir, w.cloud,
                       coalesce(u.uv, w.uv) as uv, case when u.uv is not null then u.last_updated else w.last_updated end as uv_updated, w.condition_text, w.last_updated, w.fetched_at,
                       a.pm2_5, a.pm10, a.us_epa_index
                from (select distinct on (province_code) * from weather_snapshots
                      where fetched_at between now() - interval '90 minutes' and now() + interval '5 minutes'
                      order by province_code, fetched_at desc, id desc) w
                left join lateral (select pm2_5, pm10, us_epa_index from aqi_snapshots
                      where province_code=w.province_code and fetched_at between now() - interval '90 minutes' and now() + interval '5 minutes'
                      order by fetched_at desc, id desc limit 1) a on true
                left join lateral (select uv, last_updated from uv_snapshots
                      where province_code=w.province_code and fetched_at between now() - interval '90 minutes' and now() + interval '5 minutes'
                      order by fetched_at desc, id desc limit 1) u on true
                order by w.province_code
                """).query().listOfRows();
    }

    public record Daily(String code, OffsetDateTime fetchedAt, JsonNode daily) {}

    // Only return cached points. A map request must never fan out to Open-Meteo.
    @GetMapping("/daily")
    public List<Daily> daily(@RequestParam(required = false) String province) {
        if (province != null && !province.matches("[0-9]{2}")) {
            throw ApiException.badRequest("Expected a two-digit province code");
        }
        // SQL LIKE underscores match exactly one character per administrative digit.
        String pattern = province == null ? "__" : province + "____";
        return db.sql("""
                select location_code, fetched_at, (payload_json::json -> 'daily')::text as daily
                from forecast_snapshots
                where fetched_at between now() - interval '2 hours' and now() + interval '5 minutes'
                  and location_code like :pattern
                order by location_code
                """).param("pattern", pattern).query((rs, index) -> new Daily(rs.getString(1),
                        rs.getObject(2, OffsetDateTime.class),
                        mapper.readTree(rs.getString(3) == null ? "null" : rs.getString(3)))).list();
    }
}
