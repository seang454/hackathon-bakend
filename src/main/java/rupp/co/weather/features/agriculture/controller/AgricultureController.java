package rupp.co.weather.features.agriculture.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import rupp.co.weather.features.agriculture.dto.CropProfileDto;
import rupp.co.weather.features.agriculture.dto.DryingWindowDto;
import rupp.co.weather.features.agriculture.dto.FarmingAdvisoryDto;
import rupp.co.weather.features.agriculture.dto.SprayWindowDto;
import rupp.co.weather.features.agriculture.service.AgricultureAdvisoryService;

import java.util.List;

@Validated
@RestController
@RequestMapping("/api/v1/agriculture")
@RequiredArgsConstructor
@Tag(name = "Agriculture", description = "Cambodian crop profiles, irrigation advice, spray windows, and solar drying windows")
public class AgricultureController {

    private final AgricultureAdvisoryService advisoryService;

    @GetMapping("/crops")
    @Operation(summary = "List all supported Cambodian crop profiles")
    public List<CropProfileDto> crops() {
        return advisoryService.getAllCrops();
    }

    @GetMapping("/advisory")
    @Operation(summary = "Full farming advisory (irrigation, spray windows, drying windows, VPD stress & field risks)")
    public FarmingAdvisoryDto advisory(
            @RequestParam @NotBlank String code,
            @RequestParam(defaultValue = "RICE_WET") String crop
    ) {
        return advisoryService.getAdvisory(code, crop);
    }

    @GetMapping("/spray-windows")
    @Operation(summary = "Best 3-hour fertilizer/pesticide spraying windows over the next 48 hours")
    public List<SprayWindowDto> sprayWindows(
            @RequestParam @NotBlank String code,
            @RequestParam(defaultValue = "RICE_WET") String crop
    ) {
        return advisoryService.getSprayWindows(code, crop);
    }

    @GetMapping("/drying-windows")
    @Operation(summary = "Best sun-drying days for rice, corn, cassava, and pepper over the next 5 days")
    public List<DryingWindowDto> dryingWindows(@RequestParam @NotBlank String code) {
        return advisoryService.getDryingWindows(code);
    }
}
