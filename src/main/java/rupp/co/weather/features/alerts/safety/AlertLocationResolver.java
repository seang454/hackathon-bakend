package rupp.co.weather.features.alerts.safety;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import rupp.co.weather.features.location.dto.LocationSearchResultDto;
import rupp.co.weather.features.location.dto.ProvinceDto;
import rupp.co.weather.features.location.service.LocationService;

import java.util.List;
import java.util.Optional;

/** Turns an administrative code into the names people use. No name means no alert, never the raw code. */
@Slf4j
@Component
@RequiredArgsConstructor
public class AlertLocationResolver {

    public static final String PHNOM_PENH = "12";

    private final LocationService locationService;

    public record LocationLabel(String code, String provinceCode, String nameEn, String nameKh, Double lat, Double lng) {
        public String name(boolean english) {
            return english ? nameEn : nameKh;
        }
    }

    public Optional<LocationLabel> resolve(String code) {
        try {
            LocationSearchResultDto place = locationService.getByCode(code);
            if (place == null || !isRealName(place.nameEn()) || !isRealName(place.nameKh())) return Optional.empty();
            boolean province = place.code().equals(place.provinceCode());
            LocationSearchResultDto parent = province ? place : locationService.getByCode(place.provinceCode());
            if (parent == null || !isRealName(parent.nameEn()) || !isRealName(parent.nameKh())) return Optional.empty();
            String provinceKh = khmerProvince(parent.code(), parent.nameKh().trim());
            return Optional.of(new LocationLabel(place.code(), parent.code(),
                    province ? parent.nameEn().trim() : place.nameEn().trim() + ", " + parent.nameEn().trim(),
                    province ? provinceKh : place.nameKh().trim() + ", " + provinceKh,
                    place.lat(), place.lng()));
        } catch (RuntimeException unknown) {
            log.warn("alert_location_unresolved code={} error={}", code, unknown.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    public List<ProvinceDto> provinces() {
        return locationService.getAllProvinces();
    }

    private static String khmerProvince(String code, String name) {
        if (name.startsWith("រាជធានី") || name.startsWith("ខេត្ត")) return name;
        return (PHNOM_PENH.equals(code) ? "រាជធានី" : "ខេត្ត") + name;
    }

    /** Must contain a letter, so an administrative code can never pass as a name. */
    static boolean isRealName(String name) {
        return name != null && name.codePoints().anyMatch(Character::isLetter);
    }
}
