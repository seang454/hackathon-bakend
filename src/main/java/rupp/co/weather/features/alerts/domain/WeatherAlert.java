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
@Table(name = "weather_alerts")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class WeatherAlert {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "rule_id")
    private Long ruleId;

    @Column(name = "location_code", nullable = false, length = 8)
    private String locationCode;

    @Column(nullable = false, length = 32)
    private String metric;

    @Column(name = "observed_value")
    private Double observedValue;

    private Double threshold;

    @Column(nullable = false, length = 20)
    private String severity;

    @Column(name = "message_en", nullable = false)
    private String messageEn;

    @Column(name = "message_kh", nullable = false)
    private String messageKh;

    @Column(name = "happening_kh")
    private String happeningKh;

    @Column(name = "happening_en")
    private String happeningEn;

    @Column(name = "impact_kh")
    private String impactKh;

    @Column(name = "impact_en")
    private String impactEn;

    @Column(name = "solution_kh")
    private String solutionKh;

    @Column(name = "solution_en")
    private String solutionEn;

    @Builder.Default
    @Column(name = "ai_analyzed", nullable = false)
    private boolean aiAnalyzed = false;

    @Column(name = "triggered_at", nullable = false)
    private OffsetDateTime triggeredAt;

    @Column(nullable = false)
    private boolean active;
}
