package rupp.co.weather.features.admin.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import rupp.co.weather.features.admin.dto.RefreshResultDto;
import rupp.co.weather.features.admin.dto.SystemStatusDto;
import rupp.co.weather.features.admin.service.AdminService;

@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
@Tag(name = "Admin", description = "System status, data-quality report, and manual sync triggers")
public class AdminController {

    private final AdminService adminService;

    @GetMapping("/status")
    @Operation(summary = "View DB row counts, SSE subscribers, and latest DataEF data-quality report")
    public SystemStatusDto status() {
        return adminService.getSystemStatus();
    }

    @PostMapping("/locations/sync")
    @Operation(summary = "Manually trigger async DataEF location hierarchy & coordinate sync")
    public RefreshResultDto syncLocations() {
        return adminService.triggerLocationSync();
    }

    @PostMapping("/weather/refresh")
    @Operation(summary = "Manually refresh DataEF weather/AQI/UV and Open-Meteo forecasts for all 25 provinces")
    public RefreshResultDto refreshWeather() {
        return adminService.triggerWeatherRefresh();
    }
}
