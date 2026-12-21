package rupp.co.weather.config;

import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.cache.support.SimpleCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.List;

/**
 * Per-cache Caffeine configuration: 6h TTL for static locations & GeoJSON boundaries,
 * 30m TTL for volatile weather, forecast, overlay, marine, and flood data.
 */
@Configuration
@EnableCaching
public class CacheConfig {

    @Bean
    public CacheManager cacheManager() {
        SimpleCacheManager manager = new SimpleCacheManager();
        manager.setCaches(List.of(
                // Static / infrequently updated data (6 hours)
                buildCache("provinces", 50, Duration.ofHours(6)),
                buildCache("districtsByProvince", 100, Duration.ofHours(6)),
                buildCache("communesByDistrict", 500, Duration.ofHours(6)),
                buildCache("villagesByCommune", 2_500, Duration.ofHours(6)),
                buildCache("allVillages", 2, Duration.ofHours(6)),
                buildCache("locationByCode", 20_000, Duration.ofHours(6)),
                buildCache("geoBoundaries", 10, Duration.ofHours(6)),

                // Volatile weather & forecast data (30 minutes)
                buildCache("currentWeather", 2_000, Duration.ofMinutes(30)),
                buildCache("forecastByCode", 2_000, Duration.ofMinutes(30)),
                buildCache("airQualityByCode", 1_000, Duration.ofMinutes(30)),
                buildCache("floodByCode", 1_000, Duration.ofMinutes(30)),
                buildCache("marineByCode", 500, Duration.ofMinutes(30)),
                buildCache("mapOverlays", 20, Duration.ofMinutes(30)),
                buildCache("provinceLeaderboard", 20, Duration.ofMinutes(30))
        ));
        return manager;
    }

    private CaffeineCache buildCache(String name, long maxSize, Duration ttl) {
        return new CaffeineCache(name, Caffeine.newBuilder()
                .maximumSize(maxSize)
                .expireAfterWrite(ttl)
                .recordStats()
                .build());
    }
}
