package rupp.co.weather.features.alerts.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record AlertRuleRequestDto(
        @NotBlank String locationCode,
        @NotBlank String metric,   // TEMP_C | PRECIP_MM | PM25 | UV | WIND_KPH
        @NotNull Double threshold,
        String severity            // LOW | MEDIUM | HIGH | CRITICAL
) {
}
