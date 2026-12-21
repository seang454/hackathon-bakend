package rupp.co.weather.features.location.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "provinces")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Province {

    @Id
    @Column(length = 2)
    private String code;

    @Column(name = "name_kh", nullable = false, length = 150)
    private String nameKh;

    @Column(name = "name_en", nullable = false, length = 150)
    private String nameEn;

    @Column(name = "weather_api_province", nullable = false, length = 100)
    private String weatherApiProvince;

    private Double lat;
    private Double lng;

    @Column(name = "coord_source", length = 30)
    private String coordSource;
}
