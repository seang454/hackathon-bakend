package rupp.co.weather.features.agriculture.dto;

import rupp.co.weather.features.agriculture.domain.CropProfile;

public record CropProfileDto(
        String code,
        String nameEn,
        String nameKh,
        double minTempC,
        double maxTempC,
        double maxSprayWindKph,
        double dailyWaterNeedMm,
        double minSoilMoisture,
        String descriptionEn,
        String descriptionKh
) {
    public static CropProfileDto from(CropProfile c) {
        return new CropProfileDto(
                c.getCode(), c.getNameEn(), c.getNameKh(),
                c.getMinTempC(), c.getMaxTempC(), c.getMaxSprayWindKph(),
                c.getDailyWaterNeedMm(), c.getMinSoilMoisture(),
                c.getDescriptionEn(), c.getDescriptionKh()
        );
    }
}
