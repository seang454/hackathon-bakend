package rupp.co.weather.features.billing.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.billing.client.BakongClient;
import rupp.co.weather.features.billing.config.BakongProperties;
import rupp.co.weather.features.billing.domain.PaymentTransaction;
import rupp.co.weather.features.billing.domain.SubscriptionPlan;
import rupp.co.weather.features.billing.domain.UserSubscription;
import rupp.co.weather.features.billing.dto.CheckoutRequestDto;
import rupp.co.weather.features.billing.dto.CheckoutResponseDto;
import rupp.co.weather.features.billing.dto.PaymentStatusDto;
import rupp.co.weather.features.billing.repository.PaymentTransactionRepository;
import rupp.co.weather.features.billing.repository.SubscriptionPlanRepository;
import rupp.co.weather.features.billing.repository.UserSubscriptionRepository;
import rupp.co.weather.features.notification.service.NotificationService;
import tools.jackson.databind.JsonNode;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class BillingService {

    private static final List<String> CHECKED_STATUSES = List.of("PENDING", "EXPIRED");
    private static final int CHECK_BATCH = 20;
    private static final int CHECK_DAYS = 30;

    private final SubscriptionPlanRepository planRepository;
    private final UserSubscriptionRepository subscriptionRepository;
    private final PaymentTransactionRepository transactionRepository;
    private final BakongClient bakongClient;
    private final BakongProperties bakongProperties;
    private final TransactionTemplate transactionTemplate;
    private final ObjectProvider<NotificationService> notificationServiceProvider;

    public List<SubscriptionPlan> listPlans() {
        return planRepository.findByActiveTrueOrderByPriceUsdAsc();
    }

    /** With two paid plans at once the better one counts, so an upgrade works even when the older plan ends later. */
    public UserSubscription getActiveSubscription(Long userId) {
        if (userId == null) {
            return null;
        }
        return subscriptionRepository.findBest(userId).orElse(null);
    }

    public SubscriptionPlan getEffectivePlan(Long userId) {
        UserSubscription active = getActiveSubscription(userId);
        String planCode = active != null ? active.getPlanCode() : "FREE";
        return planRepository.findById(planCode).orElseGet(() -> SubscriptionPlan.builder()
                .code("FREE")
                .nameEn("Free")
                .nameKh("ឥតគិតថ្លៃ")
                .priceUsd(0.0)
                .durationDays(3650)
                .maxFavoriteLocations(2)
                .aiDailyLimit(5)
                .apiAccess(false)
                .active(true)
                .build());
    }

    @Transactional
    public CheckoutResponseDto createKhqrCheckout(Long userId, CheckoutRequestDto req) {
        if (!bakongProperties.isMockMode() && (!bakongProperties.isEnabled()
                || bakongProperties.getToken().isBlank() || bakongProperties.getAccountId().isBlank())) {
            throw ApiException.serviceUnavailable("Bakong KHQR payment verification is temporarily unavailable. Please try again later.");
        }
        String code = req.planCode().trim().toUpperCase();
        SubscriptionPlan plan = planRepository.findById(code)
                .orElseThrow(() -> ApiException.notFound("Plan not found: " + code));
        if (plan.getPriceUsd() <= 0) {
            throw ApiException.badRequest("FREE plan does not require KHQR checkout");
        }
        if (!plan.isActive()) {
            throw ApiException.badRequest("This plan is not on sale");
        }

        String billNumber = "CW-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String currency = bakongProperties.getCurrency().trim().toUpperCase(java.util.Locale.ROOT);
        if (!List.of("USD", "KHR").contains(currency)) throw ApiException.serviceUnavailable("Unsupported currency");
        double baseUsd = bakongProperties.isTestMode() ? bakongProperties.getTestPrice() : plan.getPriceUsd();
        double amount = "KHR".equalsIgnoreCase(currency) ? Math.round(baseUsd * 4100.0) : baseUsd;

        OffsetDateTime now = OffsetDateTime.now();
        String khqr = bakongClient.generateKhqr(amount, currency, billNumber, now.toInstant(), qrEnd(now).toInstant());
        String md5 = bakongClient.md5Hex(khqr);

        int windowMinutes = bakongProperties.getPaymentPendingWindowMinutes() > 0
                ? bakongProperties.getPaymentPendingWindowMinutes()
                : bakongProperties.getQrExpirationMinutes();
        OffsetDateTime expiresAt = now.plusMinutes(windowMinutes);

        PaymentTransaction tx = transactionRepository.save(PaymentTransaction.builder()
                .userId(userId)
                .planCode(plan.getCode())
                .amount(amount)
                .currency(currency)
                .khqrString(khqr)
                .md5(md5)
                .status("PENDING")
                .createdAt(now)
                .expiresAt(expiresAt)
                .nextCheckAt(now.plusMinutes(1))
                .build());

        return checkoutOf(tx);
    }

    public List<CheckoutResponseDto> listPendingPayments(Long userId) {
        return transactionRepository.findByUserIdAndStatusAndExpiresAtAfterOrderByCreatedAtDesc(
                userId, "PENDING", OffsetDateTime.now(), Limit.of(3)).stream().map(this::checkoutOf).toList();
    }

    private CheckoutResponseDto checkoutOf(PaymentTransaction tx) {
        return new CheckoutResponseDto(
                tx.getId(),
                tx.getPlanCode(),
                tx.getAmount(),
                tx.getCurrency(),
                tx.getKhqrString(),
                tx.getMd5(),
                tx.getStatus(),
                bakongProperties.isProxyMode() ? "proxy" : "direct",
                bakongProperties.getPollIntervalMs(),
                tx.getExpiresAt(),
                qrEnd(tx.getCreatedAt())
        );
    }

    private OffsetDateTime qrEnd(OffsetDateTime createdAt) {
        return createdAt.plusMinutes(Math.max(1, bakongProperties.getQrExpirationMinutes()));
    }

    public PaymentStatusDto verifyPayment(Long userId, String md5) {
        PaymentTransaction tx = transactionRepository.findByMd5AndUserId(md5.trim(), userId)
                .orElseThrow(() -> ApiException.notFound("Payment transaction not found for md5=" + md5));

        if ("PAID".equals(tx.getStatus())) {
            return new PaymentStatusDto(tx.getMd5(), tx.getPlanCode(), "PAID", true, tx.getPaidAt(), tx.getExpiresAt(), "Payment already verified.");
        }

        if (!CHECKED_STATUSES.contains(tx.getStatus())) return statusOf(tx);
        if (bakongProperties.isMockMode() && "PENDING".equals(tx.getStatus())) return activate(tx, "{\"mock\":true}");
        return checkWithBakong(tx);
    }

    /** Asks Bakong first, so a payment that was already made starts the plan and is not lost. */
    public PaymentStatusDto cancelPayment(Long userId, String md5) {
        PaymentTransaction tx = transactionRepository.findByMd5AndUserId(md5.trim(), userId)
                .orElseThrow(() -> ApiException.notFound("Payment transaction not found for md5=" + md5));
        if (!"PENDING".equals(tx.getStatus())) return statusOf(tx);
        try {
            PaymentStatusDto checked = checkWithBakong(tx);
            // PAID, or paid with other details: that one needs a person to look at it.
            if (!"PENDING".equals(checked.status())) return checked;
        } catch (RuntimeException ex) {
            log.warn("Payment {} is cancelled without an answer from Bakong: {}", tx.getId(), ex.getClass().getSimpleName());
        }
        transactionTemplate.executeWithoutResult(status ->
                transactionRepository.cancelPending(tx.getId(), OffsetDateTime.now().plusMinutes(1)));
        return reload(tx);
    }

    /** Also used for EXPIRED payments: Bakong may confirm a payment late, and older QR codes had no end time. */
    private PaymentStatusDto checkWithBakong(PaymentTransaction tx) {
        // Perform external Bakong HTTP call outside any database transaction
        JsonNode bakongRes = bakongClient.checkTransactionByMd5(tx.getMd5());
        if (bakongRes != null && bakongRes.path("responseCode").isIntegralNumber() && bakongRes.path("responseCode").asInt() == 0) {
            if (!matchesPayment(tx, bakongRes.path("data"), bakongProperties.getAccountId())) {
                log.error("Bakong reports payment {} as paid, but the details do not match. It needs a manual check.", tx.getId());
                return new PaymentStatusDto(tx.getMd5(), tx.getPlanCode(), "FAILED", false, null, tx.getExpiresAt(),
                        "Payment details missing or inconsistent.");
            }
            return activate(tx, bakongRes.toString());
        }

        // Only a clear "not paid" may close a payment. When Bakong gives no answer, it stays open and is checked again.
        if ("PENDING".equals(tx.getStatus()) && notPaid(bakongRes) && !tx.getExpiresAt().isAfter(OffsetDateTime.now())) {
            transactionTemplate.executeWithoutResult(status -> transactionRepository.expirePending(tx.getId()));
            return reload(tx);
        }
        if (!"PENDING".equals(tx.getStatus())) return statusOf(tx);
        return new PaymentStatusDto(tx.getMd5(), tx.getPlanCode(), "PENDING", false, null, tx.getExpiresAt(),
                bakongRes == null ? "Payment not confirmed yet." : bakongRes.path("responseMessage").asString("Payment not received yet."));
    }

    /** Bakong answers responseCode 1 with errorCode 1 (transaction not found) or 3 (transaction failed). */
    private static boolean notPaid(JsonNode response) {
        if (response == null || response.path("responseCode").asInt(-1) != 1) return false;
        int error = response.path("errorCode").asInt(-1);
        return error == 1 || error == 3;
    }

    /** Finds payments whose buyer closed the page. Each row is claimed first, so several pods never check it together. */
    public void checkUnfinishedPayments() {
        if (bakongProperties.isMockMode() || !bakongProperties.isEnabled()
                || bakongProperties.getToken() == null || bakongProperties.getToken().isBlank()) return;
        OffsetDateTime now = OffsetDateTime.now();
        for (PaymentTransaction tx : transactionRepository.findDueForCheck(now, now.minusDays(CHECK_DAYS), Limit.of(CHECK_BATCH))) {
            Integer claimed = transactionTemplate.execute(status ->
                    transactionRepository.claimCheck(tx.getId(), now, nextCheck(tx, now)));
            if (claimed == null || claimed != 1) continue;
            try {
                if (checkWithBakong(tx).subscriptionActivated()) log.info("Payment {} was confirmed by the background check", tx.getId());
            } catch (RuntimeException ex) {
                // Bakong is probably down. Every open payment stays open and is tried again later.
                log.warn("Payment check stopped at payment {}: {}", tx.getId(), ex.getClass().getSimpleName());
                return;
            }
        }
    }

    /** Often at first, then less. The server stops {@value #CHECK_DAYS} days after checkout; the buyer can still ask for a check. */
    static OffsetDateTime nextCheck(PaymentTransaction tx, OffsetDateTime now) {
        // The QR code may still be paid just after it was made, also when the buyer cancelled.
        if (tx.getCreatedAt().plusMinutes(15).isAfter(now)) return now.plusMinutes(1);
        if ("EXPIRED".equals(tx.getStatus())) {
            return now.plusHours(tx.getExpiresAt().plusDays(7).isAfter(now) ? 6 : 24);
        }
        if (tx.getCreatedAt().plusHours(2).isAfter(now)) return now.plusMinutes(5);
        return now.plusMinutes(30);
    }

    static boolean matchesPayment(PaymentTransaction tx, JsonNode data, String merchant) {
        JsonNode amount = data.path("amount");
        return merchant != null && !merchant.isBlank() && merchant.trim().equals(data.path("toAccountId").asString(""))
                && tx.getCurrency().equalsIgnoreCase(data.path("currency").asString(""))
                && amount.isNumber() && Double.isFinite(amount.asDouble()) && tx.getAmount() > 0
                && amount.decimalValue().compareTo(java.math.BigDecimal.valueOf(tx.getAmount())) == 0;
    }

    private PaymentStatusDto activate(PaymentTransaction tx, String response) {
        final SubscriptionPlan[] activatedPlan = new SubscriptionPlan[1];
        transactionTemplate.executeWithoutResult(status -> {
            OffsetDateTime now = OffsetDateTime.now();
            if (transactionRepository.markPaidIfPending(tx.getMd5(), tx.getUserId(), now, response) == 1) {
                SubscriptionPlan plan = planRepository.findById(tx.getPlanCode()).orElseThrow();
                subscriptionRepository.lockUser(tx.getUserId());
                // Renewing the same plan early adds the new days after the days already paid for.
                OffsetDateTime startsAt = subscriptionRepository
                        .findTopByUserIdAndPlanCodeAndStatusOrderByExpiresAtDesc(tx.getUserId(), plan.getCode(), "ACTIVE")
                        .map(UserSubscription::getExpiresAt).filter(end -> end.isAfter(now)).orElse(now);
                subscriptionRepository.save(UserSubscription.builder()
                        .userId(tx.getUserId()).planCode(plan.getCode()).status("ACTIVE")
                        .startsAt(startsAt).expiresAt(startsAt.plusDays(plan.getDurationDays())).createdAt(now).build());
                activatedPlan[0] = plan;
            }
        });
        if (activatedPlan[0] != null) {
            NotificationService notifier = notificationServiceProvider.getIfAvailable();
            if (notifier != null) {
                notifier.notifyPlanActivated(
                        tx.getUserId(),
                        activatedPlan[0].getNameEn(),
                        activatedPlan[0].getNameKh(),
                        activatedPlan[0].getAiDailyLimit()
                );
            }
        }
        return reload(tx);
    }

    private PaymentStatusDto reload(PaymentTransaction tx) {
        return statusOf(transactionRepository.findByMd5AndUserId(tx.getMd5(), tx.getUserId()).orElseThrow());
    }

    private PaymentStatusDto statusOf(PaymentTransaction tx) {
        boolean paid = "PAID".equals(tx.getStatus());
        return new PaymentStatusDto(tx.getMd5(), tx.getPlanCode(), tx.getStatus(), paid, tx.getPaidAt(),
                tx.getExpiresAt(), paid ? "Payment verified." : "Payment status: " + tx.getStatus());
    }
}
