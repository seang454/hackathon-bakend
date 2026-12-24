package rupp.co.weather.features.notification.domain;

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
@Table(name = "notification_logs")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class NotificationLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "subscription_id")
    private Long subscriptionId;

    @Column(nullable = false, length = 20)
    private String channel;

    @Column(nullable = false, length = 255)
    private String target;

    @Column(nullable = false)
    private String message;

    @Column(nullable = false, length = 20)
    private String status; // SENT | SKIPPED | FAILED | UNKNOWN | SUPPRESSED | RECORDED

    @Column(name = "sent_at", nullable = false)
    private OffsetDateTime sentAt;

    @Column(name = "error_message")
    private String errorMessage;

    @Column(name = "event_type", length = 40)
    private String eventType; // NotificationEvent, or LEGACY for rows written before V16

    @Column(name = "user_id")
    private Long userId;

    @Column(name = "alert_id")
    private Long alertId;
}
