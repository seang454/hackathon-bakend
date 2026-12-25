package rupp.co.weather.features.billing.repository;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import rupp.co.weather.features.billing.domain.PaymentTransaction;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

public interface PaymentTransactionRepository extends JpaRepository<PaymentTransaction, Long> {

    Optional<PaymentTransaction> findByMd5AndUserId(String md5, Long userId);

    @Modifying(clearAutomatically = true)
    @Query("UPDATE PaymentTransaction t SET t.status = 'EXPIRED' WHERE t.id = :id AND t.status = 'PENDING'")
    int expirePending(@Param("id") Long id);

    /** A cancelled payment is closed like an unpaid one, so money that still arrives is found by the background check. */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE PaymentTransaction t SET t.status = 'EXPIRED', t.nextCheckAt = :nextCheck WHERE t.id = :id AND t.status = 'PENDING'")
    int cancelPending(@Param("id") Long id, @Param("nextCheck") OffsetDateTime nextCheck);

    List<PaymentTransaction> findByUserIdAndStatusAndExpiresAtAfterOrderByCreatedAtDesc(
            Long userId, String status, OffsetDateTime now, Limit limit);

    /** A PENDING row without a check time was written by a release that did not set one. */
    @Query("""
            SELECT t FROM PaymentTransaction t
            WHERE t.createdAt > :oldest
              AND ((t.status = 'PENDING' AND t.nextCheckAt IS NULL)
                OR (t.status IN ('PENDING', 'EXPIRED') AND t.nextCheckAt <= :now))
            ORDER BY t.nextCheckAt ASC NULLS FIRST, t.id ASC
            """)
    List<PaymentTransaction> findDueForCheck(
            @Param("now") OffsetDateTime now, @Param("oldest") OffsetDateTime oldest, Limit limit);

    /** Every payment that can still turn out to be paid. They travel along in a request that is sent anyway. */
    @Query("""
            SELECT t FROM PaymentTransaction t
            WHERE t.createdAt > :oldest AND t.status IN ('PENDING', 'EXPIRED')
            ORDER BY t.nextCheckAt ASC NULLS FIRST, t.id ASC
            """)
    List<PaymentTransaction> findOpen(@Param("oldest") OffsetDateTime oldest, Limit limit);

    /** Only one pod wins the row. */
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE PaymentTransaction t SET t.nextCheckAt = :next, t.lastCheckedAt = :now, t.checkCount = t.checkCount + 1
            WHERE t.id = :id AND t.status IN ('PENDING', 'EXPIRED')
              AND (t.nextCheckAt IS NULL OR t.nextCheckAt <= :now)
            """)
    int claimCheck(@Param("id") Long id, @Param("now") OffsetDateTime now, @Param("next") OffsetDateTime next);

    /** The buyer asks before the next planned check. One buyer cannot use up the requests of everybody. */
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE PaymentTransaction t SET t.nextCheckAt = :next, t.lastCheckedAt = :now, t.checkCount = t.checkCount + 1
            WHERE t.id = :id AND t.status IN ('PENDING', 'EXPIRED') AND t.checkCount < :most
              AND (t.lastCheckedAt IS NULL OR t.lastCheckedAt <= :before)
            """)
    int claimForBuyer(@Param("id") Long id, @Param("now") OffsetDateTime now, @Param("before") OffsetDateTime before,
                      @Param("most") int most, @Param("next") OffsetDateTime next);

    @Modifying(clearAutomatically = true)
    @Query("UPDATE PaymentTransaction t SET t.nextCheckAt = :at WHERE t.id = :id AND t.nextCheckAt > :at AND t.status IN ('PENDING', 'EXPIRED')")
    int checkSooner(@Param("id") Long id, @Param("at") OffsetDateTime at);

    @Modifying(clearAutomatically = true)
    @Query("UPDATE PaymentTransaction t SET t.nextCheckAt = :next WHERE t.id = :id AND t.status IN ('PENDING', 'EXPIRED')")
    int planCheck(@Param("id") Long id, @Param("next") OffsetDateTime next);

    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE PaymentTransaction t
            SET t.status = 'PAID', t.paidAt = :paidAt, t.bakongResponse = :bakongResponse, t.confirmedBy = :confirmedBy
            WHERE t.md5 = :md5 AND t.userId = :userId AND t.status IN ('PENDING', 'EXPIRED')
            """)
    int markPaidIfPending(
            @Param("md5") String md5,
            @Param("userId") Long userId,
            @Param("paidAt") OffsetDateTime paidAt,
            @Param("bakongResponse") String bakongResponse,
            @Param("confirmedBy") Long confirmedBy
    );
}
