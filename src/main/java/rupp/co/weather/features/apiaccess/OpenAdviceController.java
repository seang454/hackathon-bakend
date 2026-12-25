package rupp.co.weather.features.apiaccess;

import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import rupp.co.weather.features.agriculture.dto.CropProfileDto;
import rupp.co.weather.features.agriculture.dto.FarmingAdvisoryDto;
import rupp.co.weather.features.agriculture.service.AgricultureAdvisoryService;
import rupp.co.weather.features.ai.dto.AiAskResponseDto;
import rupp.co.weather.features.ai.service.AiAdvisorService;
import rupp.co.weather.features.alerts.domain.WeatherAlert;
import rupp.co.weather.features.alerts.dto.FloodRiskDto;
import rupp.co.weather.features.alerts.service.AlertService;
import rupp.co.weather.features.location.service.LocationService;

import java.time.OffsetDateTime;
import java.util.List;

/** Advice, warnings and AI for customers with an API key. */
@Validated
@RestController
@RequestMapping("/api/v1/open")
@RequiredArgsConstructor
@Tag(name = "Open advice", description = "Farming advice, warnings, flood estimate and AI. Needs the X-Api-Key header")
public class OpenAdviceController {

    static final String NOTICE_EN = "Automatic information, not an official warning. Follow the authorities.";
    static final String NOTICE_KH = "ព័ត៌មានស្វ័យប្រវត្តិ មិនមែនជាការព្រមានផ្លូវការទេ។ សូមធ្វើតាមអាជ្ញាធរ។";
    private static final String EMPTY_EN = " An empty list does not mean that the place is safe or that it was checked.";
    private static final String EMPTY_KH = " បញ្ជីទទេមិនមានន័យថាទីតាំងនោះមានសុវត្ថិភាព ឬត្រូវបានពិនិត្យទេ។";

    private final LocationService locations;
    private final AgricultureAdvisoryService farming;
    private final AlertService alerts;
    private final AiAdvisorService advisor;

    public record AlertsDto(boolean official, String noticeEn, String noticeKh, String locationCode, OffsetDateTime answeredAt,
                            List<WeatherAlert> alerts) {}

    public record FloodDto(boolean official, String noticeEn, String noticeKh, String source, OffsetDateTime answeredAt, FloodRiskDto estimate) {}

    public record QuestionDto(@NotBlank @Size(max = 1000) String question, @Size(max = 8) String code, @Size(max = 32) String crop) {}

    @GetMapping("/farming/crops")
    public List<CropProfileDto> crops() {
        return farming.getAllCrops();
    }

    @GetMapping("/farming/advice")
    public FarmingAdvisoryDto advice(@RequestParam @NotBlank String code, @RequestParam @NotBlank String crop) {
        return farming.getAdvisory(code, crop);
    }

    /** An unknown place is an error: an empty list could be read as "no danger". */
    @GetMapping("/alerts")
    public AlertsDto alerts(@RequestParam @NotBlank String code) {
        String place = locations.getByCode(code).code();
        return new AlertsDto(false, NOTICE_EN + EMPTY_EN, NOTICE_KH + EMPTY_KH, place, OffsetDateTime.now(),
                alerts.listActiveAlerts(place, null));
    }

    @GetMapping("/flood-risk")
    public FloodDto flood(@RequestParam @NotBlank String code) {
        return new FloodDto(false, NOTICE_EN, NOTICE_KH, "Open-Meteo flood and weather forecast models", OffsetDateTime.now(),
                alerts.getFloodRisk(code));
    }

    @PostMapping("/ai/ask")
    public AiAskResponseDto ask(@AuthenticationPrincipal ApiKeyFilter.Caller caller, @Valid @RequestBody QuestionDto body) {
        String code = body.code() == null || body.code().isBlank() ? null : locations.getByCode(body.code()).code();
        return advisor.askForApi(code, body.crop(), body.question(), caller.userId(), ApiKeyService.AI_DAILY);
    }
}
