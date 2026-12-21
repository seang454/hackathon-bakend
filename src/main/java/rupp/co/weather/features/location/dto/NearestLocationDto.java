package rupp.co.weather.features.location.dto;

public record NearestLocationDto(
        String level,
        String code,
        String provinceCode,
        String districtCode,
        String communeCode,
        String nameKh,
        String nameEn,
        Double lat,
        Double lng,
        double distanceKm
) {
}
