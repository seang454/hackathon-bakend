package rupp.co.weather.features.agriculture.domain;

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
@Table(name = "crop_profiles")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CropProfile {

    @Id
    @Column(length = 32)
    private String code;

    @Column(name = "name_en", nullable = false, length = 100)
    private String nameEn;

    @Column(name = "name_kh", nullable = false, length = 100)
    private String nameKh;

    @Column(name = "min_temp_c", nullable = false)
    private double minTempC;

    @Column(name = "max_temp_c", nullable = false)
    private double maxTempC;

    @Column(name = "max_spray_wind_kph", nullable = false)
    private double maxSprayWindKph;

    @Column(name = "daily_water_need_mm", nullable = false)
    private double dailyWaterNeedMm;

    @Column(name = "min_soil_moisture", nullable = false)
    private double minSoilMoisture;

    @Column(name = "description_en")
    private String descriptionEn;

    @Column(name = "description_kh")
    private String descriptionKh;
}
