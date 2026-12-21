package rupp.co.weather.features.weather.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.OffsetDateTime;

@Entity
@Table(name = "aqi_snapshots")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AqiSnapshot {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "province_code", nullable = false, length = 2)
    private String provinceCode;

    @Column(name = "pm2_5")
    private Double pm25;

    private Double pm10;
    private Double co;
    private Double no2;
    private Double o3;
    private Double so2;

    @Column(name = "us_epa_index")
    private Integer usEpaIndex;

    @Column(name = "gb_defra_index")
    private Integer gbDefraIndex;

    @Column(name = "fetched_at", nullable = false)
    private OffsetDateTime fetchedAt;
}
