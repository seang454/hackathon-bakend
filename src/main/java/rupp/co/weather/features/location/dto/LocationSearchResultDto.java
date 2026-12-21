package rupp.co.weather.features.location.dto;

public record LocationSearchResultDto(
        String level,
        String code,
        String provinceCode,
        String nameKh,
        String nameEn,
        Double lat,
        Double lng
) {
}
