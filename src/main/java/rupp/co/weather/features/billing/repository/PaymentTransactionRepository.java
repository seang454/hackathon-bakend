package rupp.co.weather.features.billing.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import rupp.co.weather.features.billing.domain.PaymentTransaction;

import java.time.OffsetDateTime;
import java.util.Optional;

public interface PaymentTransactionRepository extends JpaRepository<PaymentTransaction, Long> {

    Optional<PaymentTransaction> findByMd5AndUserId(String md5, Long userId);

    @Modifying(clearAutomatically = true)
    @Query("UPDATE PaymentTransaction t SET t.status = 'EXPIRED' WHERE t.id = :id AND t.status = 'PENDING'")
    int expirePending(@Param("id") Long id);

    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE PaymentTransaction t
            SET t.status = 'PAID', t.paidAt = :paidAt, t.bakongResponse = :bakongResponse
            WHERE t.md5 = :md5 AND t.userId = :userId AND t.status = 'PENDING' AND t.expiresAt > :paidAt
            """)
    int markPaidIfPending(
            @Param("md5") String md5,
            @Param("userId") Long userId,
            @Param("paidAt") OffsetDateTime paidAt,
            @Param("bakongResponse") String bakongResponse
    );
}
