package rupp.co.weather.features.location.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import rupp.co.weather.features.location.domain.LocationSyncReport;
import rupp.co.weather.features.location.dto.CommuneDto;
import rupp.co.weather.features.location.dto.DistrictDto;
import rupp.co.weather.features.location.dto.LocationSearchResultDto;
import rupp.co.weather.features.location.dto.NearestLocationDto;
import rupp.co.weather.features.location.dto.ProvinceDto;
import rupp.co.weather.features.location.dto.VillageDto;
import rupp.co.weather.features.location.service.LocationService;

import java.util.List;

@Validated
@RestController
@RequestMapping("/api/v1/locations")
@RequiredArgsConstructor
@Tag(name = "Locations", description = "Cambodia 2025 administrative hierarchy, search, and GPS lookup")
public class LocationController {

    private final LocationService locationService;

    @GetMapping("/provinces")
    @Operation(summary = "List all 25 provinces of Cambodia")
    public List<ProvinceDto> getProvinces() {
        return locationService.getAllProvinces();
    }

    @GetMapping("/provinces/{provinceCode}/districts")
    @Operation(summary = "List districts inside a province")
    public List<DistrictDto> getDistricts(@PathVariable String provinceCode) {
        return locationService.getDistrictsByProvince(provinceCode);
    }

    @GetMapping("/districts/{districtCode}/communes")
    @Operation(summary = "List communes inside a district")
    public List<CommuneDto> getCommunes(@PathVariable String districtCode) {
        return locationService.getCommunesByDistrict(districtCode);
    }

    @GetMapping("/communes/{communeCode}/villages")
    @Operation(summary = "List villages inside a commune")
    public List<VillageDto> getVillages(@PathVariable String communeCode) {
        return locationService.getVillagesByCommune(communeCode);
    }

    @GetMapping("/{code}")
    @Operation(summary = "Lookup any province (2d), district (4d), commune (6d), or village (8d) by code")
    public LocationSearchResultDto getByCode(@PathVariable String code) {
        return locationService.getByCode(code);
    }

    @GetMapping("/search")
    @Operation(summary = "Search Khmer or English location names across all levels")
    public List<LocationSearchResultDto> search(
            @RequestParam("q") @NotBlank String query,
            @RequestParam(defaultValue = "20") int limit
    ) {
        return locationService.search(query, limit);
    }

    @GetMapping("/nearest")
    @Operation(summary = "Find the nearest Cambodian village from GPS coordinates")
    public NearestLocationDto nearest(@RequestParam double lat, @RequestParam double lng) {
        return locationService.findNearest(lat, lng);
    }

    @GetMapping("/sync-report")
    @Operation(summary = "View the latest DataEF location sync & data-quality report")
    public LocationSyncReport syncReport() {
        return locationService.getLatestSyncReport();
    }
}
