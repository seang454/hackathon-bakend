package rupp.co.weather.features.location.dto;

import rupp.co.weather.features.location.domain.District;

public record DistrictDto(
        String code,
        String provinceCode,
        String nameKh,
        String nameEn,
        Double lat,
        Double lng,
        String coordSource
) {
    public static DistrictDto from(District d) {
        return new DistrictDto(
                d.getCode(),
                d.getProvinceCode(),
                d.getNameKh(),
                d.getNameEn(),
                d.getLat(),
                d.getLng(),
                d.getCoordSource()
        );
    }
}
