package rupp.co.weather.features.agriculture.dto;

import java.time.OffsetDateTime;
import java.util.List;

public record FarmingAdvisoryDto(
        String locationCode,
        String locationNameEn,
        String locationNameKh,
        CropProfileDto crop,
        OffsetDateTime forecastFetchedAt,
        IrrigationAdviceDto irrigation,
        List<SprayWindowDto> bestSprayWindows,
        List<DryingWindowDto> dryingWindows,
        String cropStressLevel,
        Double currentVpdKpa,
        List<String> fieldRisksEn,
        List<String> fieldRisksKh,
        boolean experimental,
        String noticeEn,
        String noticeKh
) {
}
