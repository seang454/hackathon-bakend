package rupp.co.weather.features.ai.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import rupp.co.weather.features.ai.service.PlaceNames.Found;
import rupp.co.weather.features.location.dto.LocationSearchResultDto;
import rupp.co.weather.features.location.repository.CommuneRepository;
import rupp.co.weather.features.location.repository.DistrictRepository;
import rupp.co.weather.features.location.repository.ProvinceRepository;
import rupp.co.weather.features.location.repository.VillageRepository;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Keeps the names of all provinces, districts and communes in memory for an hour. Villages are looked up when needed. */
@Component
@RequiredArgsConstructor
class PlaceDirectory {

    private static final long KEEP_NANOS = Duration.ofHours(1).toNanos();

    private final ProvinceRepository provinces;
    private final DistrictRepository districts;
    private final CommuneRepository communes;
    private final VillageRepository villages;

    private record Loaded(PlaceNames names, long at) {}

    private volatile Loaded loaded;

    Found find(String question, String chosenCode) {
        return names().find(question, chosenCode, this::villagesNamed);
    }

    private PlaceNames names() {
        Loaded current = loaded;
        if (current != null && !current.names().isEmpty() && System.nanoTime() - current.at() < KEEP_NANOS) return current.names();
        List<LocationSearchResultDto> all = new ArrayList<>();
        provinces.findAll().forEach(p -> all.add(new LocationSearchResultDto("province", p.getCode(), p.getCode(), p.getNameKh(), p.getNameEn(), p.getLat(), p.getLng())));
        districts.findAll().forEach(d -> all.add(new LocationSearchResultDto("district", d.getCode(), d.getProvinceCode(), d.getNameKh(), d.getNameEn(), d.getLat(), d.getLng())));
        communes.findAll().forEach(c -> all.add(new LocationSearchResultDto("commune", c.getCode(), c.getProvinceCode(), c.getNameKh(), c.getNameEn(), c.getLat(), c.getLng())));
        loaded = new Loaded(new PlaceNames(all), System.nanoTime());
        return loaded.names();
    }

    private List<LocationSearchResultDto> villagesNamed(List<String> names) {
        if (names.isEmpty()) return List.of();
        return villages.findByAnyName(names).stream()
                .map(v -> new LocationSearchResultDto("village", v.getCode(), v.getProvinceCode(), v.getNameKh(), v.getNameEn(), v.getLat(), v.getLng()))
                .toList();
    }
}
