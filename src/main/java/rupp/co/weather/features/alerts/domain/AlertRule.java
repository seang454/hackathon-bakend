package rupp.co.weather.features.alerts.domain;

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
@Table(name = "alert_rules")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AlertRule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id")
    private Long userId;

    @Column(name = "location_code", nullable = false, length = 8)
    private String locationCode;

    @Column(nullable = false, length = 32)
    private String metric; // TEMP_C | PRECIP_MM | PM25 | UV | FLOOD_DISCHARGE

    @Column(nullable = false)
    private double threshold;

    @Column(nullable = false, length = 20)
    private String severity; // LOW | MEDIUM | HIGH | CRITICAL

    @Column(nullable = false)
    private boolean active;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;
}
