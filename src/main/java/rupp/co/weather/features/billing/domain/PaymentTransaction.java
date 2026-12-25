package rupp.co.weather.features.billing.domain;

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
@Table(name = "payment_transactions")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PaymentTransaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "plan_code", nullable = false, length = 32)
    private String planCode;

    @Column(nullable = false)
    private double amount;

    @Column(nullable = false, length = 8)
    private String currency;

    @Column(name = "khqr_string", nullable = false, columnDefinition = "TEXT")
    private String khqrString;

    @Column(nullable = false, unique = true, length = 64)
    private String md5;

    @Column(nullable = false, length = 20)
    private String status; // PENDING | PAID | EXPIRED | FAILED

    @Column(name = "bakong_response", columnDefinition = "TEXT")
    private String bakongResponse;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "paid_at")
    private OffsetDateTime paidAt;

    @Column(name = "expires_at", nullable = false)
    private OffsetDateTime expiresAt;

    /** When the server asks Bakong again. */
    @Column(name = "next_check_at")
    private OffsetDateTime nextCheckAt;

    @Column(name = "last_checked_at")
    private OffsetDateTime lastCheckedAt;

    @Column(name = "check_count", nullable = false)
    private int checkCount;

    /** The administrator who confirmed this payment by hand. Null when Bakong confirmed it. */
    @Column(name = "confirmed_by")
    private Long confirmedBy;

    /** The buyer says they have paid, and Bakong has given no answer since then. A person can look for the money. */
    @Column(name = "buyer_paid_at")
    private OffsetDateTime buyerPaidAt;

    /** When the administrators were asked to look for it. */
    @Column(name = "admin_told_at")
    private OffsetDateTime adminToldAt;
}
