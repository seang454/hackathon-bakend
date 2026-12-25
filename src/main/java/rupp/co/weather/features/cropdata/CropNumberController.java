package rupp.co.weather.features.cropdata;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.config.SharedJobs;
import rupp.co.weather.features.auth.service.JwtService;

import java.time.Duration;

/** The addresses under /admin need the administrator role, see SecurityConfig. */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Tag(name = "Crop numbers", description = "Average harvests, prices, the dollar rate and soil, each with its source")
public class CropNumberController {

    private final CropNumberService numbers;
    private final CropDataImporter importer;
    private final SharedJobs jobs;

    @GetMapping("/agriculture/numbers")
    @Operation(summary = "Average harvests, reported prices, market prices and the dollar rate, with date and source")
    public CropNumberService.Numbers numbers() {
        return numbers.numbers();
    }

    @GetMapping("/agriculture/soil")
    @Operation(summary = "Topsoil of a commune from the SoilGrids map. An estimate, not a soil test")
    public CropNumberService.Soil soil(@RequestParam String code) {
        return numbers.soil(code);
    }

    @GetMapping("/admin/crop-numbers")
    public CropNumberService.AdminView adminView() {
        return numbers.adminView();
    }

    @PostMapping("/admin/crop-numbers")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void add(@AuthenticationPrincipal JwtService.JwtPrincipal admin, @RequestBody CropNumberService.NewValue value) {
        numbers.add(admin.userId(), value);
    }

    @PostMapping("/admin/crop-numbers/{id}/accept")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void accept(@AuthenticationPrincipal JwtService.JwtPrincipal admin, @PathVariable long id) {
        numbers.accept(admin.userId(), id);
    }

    @PostMapping("/admin/crop-numbers/{id}/reject")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reject(@AuthenticationPrincipal JwtService.JwtPrincipal admin, @PathVariable long id) {
        numbers.reject(admin.userId(), id);
    }

    /** Asks one source now, in the background. The result is in the admin view. */
    @PostMapping("/admin/crop-numbers/check")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void check(@RequestParam String source) {
        Runnable work = switch (source) {
            case CropDataImporter.WFP -> importer::importMarketPrices;
            case CropDataImporter.FAOSTAT -> importer::checkAverages;
            default -> throw ApiException.badRequest("Unknown source");
        };
        // The short lease also stops many clicks from downloading the file many times.
        Thread.startVirtualThread(() -> jobs.run("crop-check-" + source, Duration.ofMinutes(1), work));
    }
}
