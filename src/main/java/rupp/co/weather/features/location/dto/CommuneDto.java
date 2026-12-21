package rupp.co.weather.features.location.dto;

import rupp.co.weather.features.location.domain.Commune;

public record CommuneDto(
        String code,
        String provinceCode,
        String districtCode,
        String nameKh,
        String nameEn,
        Double lat,
        Double lng,
        String coordSource
) {
    public static CommuneDto from(Commune c) {
        return new CommuneDto(
                c.getCode(),
                c.getProvinceCode(),
                c.getDistrictCode(),
                c.getNameKh(),
                c.getNameEn(),
                c.getLat(),
                c.getLng(),
                c.getCoordSource()
        );
    }
}
