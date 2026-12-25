package rupp.co.weather.features.alerts.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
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

    @Builder.Default
    @Column(nullable = false, length = 16)
    private String lifecycle = "ACTIVE"; // AlertLifecycle

    @Column(name = "alert_type", length = 24)
    private String alertType;

    @JsonIgnore
    @Column(name = "user_id")
    private Long userId;

    @Column(name = "crop_code", length = 32)
    private String cropCode;

    @Column(name = "resolved_at")
    private OffsetDateTime resolvedAt;

    @Column(name = "resolution_reason", length = 64)
    private String resolutionReason;

    @Column(length = 80)
    private String provider;

    @Column(name = "evidence_kind", length = 24)
    private String evidenceKind;

    @Column(name = "evidence_scope", length = 24)
    private String evidenceScope;

    @Column(length = 16)
    private String unit;

    @Column(name = "period_minutes")
    private Integer periodMinutes;

    @Column(name = "observed_at")
    private OffsetDateTime observedAt;

    @Column(name = "issued_at")
    private OffsetDateTime issuedAt;

    @Column(name = "valid_from")
    private OffsetDateTime validFrom;

    @Column(name = "valid_to")
    private OffsetDateTime validTo;

    @Column(name = "retrieved_at")
    private OffsetDateTime retrievedAt;

    @Column(name = "expires_at")
    private OffsetDateTime expiresAt;

    @Column(length = 16)
    private String verification;

    @Column(length = 16)
    private String corroboration;

    @Column(name = "rule_version", length = 24)
    private String ruleVersion;

    @Column(name = "location_name_en")
    private String locationNameEn;

    @Column(name = "location_name_kh")
    private String locationNameKh;

    /** The validated evidence, checked again immediately before every external send. */
    @JsonIgnore
    @Column(name = "evidence_json")
    private String evidenceJson;

    /** Written only by AlertExplainer, so refreshing the alert can never overwrite or blank them. */
    @Column(name = "explanation_en", insertable = false, updatable = false)
    private String explanationEn;

    @Column(name = "explanation_kh", insertable = false, updatable = false)
    private String explanationKh;

    /** Set while an alert is being raised: ask for an AI explanation if it is going to be sent. */
    @JsonIgnore
    @Transient
    private boolean explain;
}
