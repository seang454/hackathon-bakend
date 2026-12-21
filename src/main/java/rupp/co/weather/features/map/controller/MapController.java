package rupp.co.weather.features.map.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import rupp.co.weather.features.map.dto.MapOverlayDto;
import rupp.co.weather.features.map.service.MapService;

import java.time.Duration;
import java.util.List;

@RestController
@RequestMapping("/api/v1/map")
@RequiredArgsConstructor
@Tag(name = "Map", description = "GeoJSON map boundaries (WGS 84) and live weather overlays for Leaflet")
public class MapController {

    private final MapService mapService;

    @GetMapping(value = "/boundaries/{level}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Fetch cached DataEF GeoJSON boundaries for province, district, or commune")
    public ResponseEntity<String> boundaries(@PathVariable String level) {
        String geoJson = mapService.getBoundariesGeoJson(level);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofHours(24)).cachePublic())
                .body(geoJson);
    }

    @GetMapping("/overlays")
    @Operation(summary = "Live province color-overlay metrics for Leaflet (temp, rain, aqi, uv)")
    public List<MapOverlayDto> overlays(@RequestParam(defaultValue = "temp") String metric) {
        return mapService.getOverlays(metric);
    }
}
