package rupp.co.weather.features.location.dto;

import rupp.co.weather.features.location.domain.Village;

public record VillageDto(
        String code,
        String provinceCode,
        String districtCode,
        String communeCode,
        String nameKh,
        String nameEn,
        Double lat,
        Double lng,
        String coordSource
) {
    public static VillageDto from(Village v) {
        return new VillageDto(
                v.getCode(),
                v.getProvinceCode(),
                v.getDistrictCode(),
                v.getCommuneCode(),
                v.getNameKh(),
                v.getNameEn(),
                v.getLat(),
                v.getLng(),
                v.getCoordSource()
        );
    }
}
