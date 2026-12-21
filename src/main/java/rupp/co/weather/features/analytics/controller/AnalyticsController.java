package rupp.co.weather.features.analytics.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import rupp.co.weather.features.analytics.dto.ClimateComparisonDto;
import rupp.co.weather.features.analytics.dto.ProvinceRankingDto;
import rupp.co.weather.features.analytics.service.AnalyticsService;
import rupp.co.weather.features.weather.dto.CurrentWeatherDto;

import java.util.Arrays;
import java.util.List;

@RestController
@RequestMapping("/api/v1/analytics")
@RequiredArgsConstructor
@Tag(name = "Analytics", description = "Province weather leaderboards, side-by-side comparisons, and historical climate summaries")
public class AnalyticsController {

    private final AnalyticsService analyticsService;

    @GetMapping("/comparison")
    @Operation(summary = "Rank all 25 provinces by temp, rain, aqi, or uv")
    public List<ProvinceRankingDto> leaderboard(@RequestParam(defaultValue = "temp") String metric) {
        return analyticsService.getProvinceLeaderboard(metric);
    }

    @GetMapping("/compare")
    @Operation(summary = "Compare up to 5 locations side-by-side (comma-separated admin codes, e.g. 12,17,02)")
    public List<CurrentWeatherDto> compare(@RequestParam String codes) {
        List<String> list = Arrays.stream(codes.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
        return analyticsService.compareLocations(list);
    }

    @GetMapping("/climate-comparison")
    @Operation(summary = "Historical annual rainfall & temperature summary via Open-Meteo Archive")
    public ClimateComparisonDto climateComparison(
            @RequestParam String code,
            @RequestParam(defaultValue = "2025") int year
    ) {
        return analyticsService.getHistoricalClimateSummary(code, year);
    }
}
