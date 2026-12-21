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
@Table(name = "weather_snapshots")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class WeatherSnapshot {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "province_code", nullable = false, length = 2)
    private String provinceCode;

    @Column(name = "temp_c")
    private Double tempC;

    @Column(name = "feelslike_c")
    private Double feelslikeC;

    private Integer humidity;

    @Column(name = "precip_mm")
    private Double precipMm;

    @Column(name = "wind_kph")
    private Double windKph;

    @Column(name = "wind_dir", length = 16)
    private String windDir;

    @Column(name = "gust_kph")
    private Double gustKph;

    @Column(name = "pressure_mb")
    private Double pressureMb;

    @Column(name = "vis_km")
    private Double visKm;

    private Integer cloud;
    private Double uv;

    @Column(name = "is_day")
    private Boolean isDay;

    @Column(name = "condition_text", length = 150)
    private String conditionText;

    @Column(name = "condition_icon", length = 255)
    private String conditionIcon;

    @Column(name = "last_updated", length = 64)
    private String lastUpdated;

    @Column(name = "fetched_at", nullable = false)
    private OffsetDateTime fetchedAt;
}
