package rupp.co.weather.features.alerts.safety;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;

/**
 * Seasonal reference for one location and calendar month, derived from that river's own record. There are no
 * default rows: without a baseline somebody has validated, flood risk stays UNKNOWN.
 */
@Entity
@Table(name = "flood_baselines")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class FloodBaseline {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "location_code", nullable = false, length = 8)
    private String locationCode;

    @Column(name = "calendar_month", nullable = false)
    private Integer calendarMonth;

    @Column(name = "river_name", nullable = false, length = 150)
    private String riverName;

    @Column(name = "segment_lat", nullable = false)
    private Double segmentLat;

    @Column(name = "segment_lng", nullable = false)
    private Double segmentLng;

    /** Seasonal discharge normally exceeded only about 10% of the time at this segment. */
    @Column(name = "discharge_p90_m3s", nullable = false)
    private Double dischargeP90M3s;

    @Column(name = "discharge_p99_m3s", nullable = false)
    private Double dischargeP99M3s;

    /** Forecast rise over today's flow that this river needs before a high flow counts as developing. */
    @Column(name = "min_relative_increase", nullable = false)
    private Double minRelativeIncrease;

    /** Seven-day rainfall at this location that independently supports rising water. */
    @Column(name = "corroborating_rain_7d_mm", nullable = false)
    private Double corroboratingRain7dMm;

    @Column(name = "years_of_record", nullable = false)
    private Integer yearsOfRecord;

    @Column(nullable = false)
    private String source;

    @Column(name = "validated_by", length = 150)
    private String validatedBy;

    @Column(name = "validated_at")
    private OffsetDateTime validatedAt;
}
