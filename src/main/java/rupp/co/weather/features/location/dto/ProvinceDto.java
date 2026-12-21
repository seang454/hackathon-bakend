package rupp.co.weather.features.location.dto;

import rupp.co.weather.features.location.domain.Province;

public record ProvinceDto(
        String code,
        String nameKh,
        String nameEn,
        String weatherApiProvince,
        Double lat,
        Double lng,
        String coordSource
) {
    public static ProvinceDto from(Province p) {
        return new ProvinceDto(
                p.getCode(),
                p.getNameKh(),
                p.getNameEn(),
                p.getWeatherApiProvince(),
                p.getLat(),
                p.getLng(),
                p.getCoordSource()
        );
    }
}
