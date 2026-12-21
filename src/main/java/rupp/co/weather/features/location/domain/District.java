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
@Table(name = "districts")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class District {

    @Id
    @Column(length = 4)
    private String code;

    @Column(name = "province_code", nullable = false, length = 2)
    private String provinceCode;

    @Column(name = "name_kh", nullable = false, length = 150)
    private String nameKh;

    @Column(name = "name_en", nullable = false, length = 150)
    private String nameEn;

    private Double lat;
    private Double lng;

    @Column(name = "coord_source", length = 30)
    private String coordSource;
}
