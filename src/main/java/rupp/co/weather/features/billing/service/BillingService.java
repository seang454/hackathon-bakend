package rupp.co.weather.features.billing.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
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

    private final SubscriptionPlanRepository planRepository;
    private final UserSubscriptionRepository subscriptionRepository;
    private final PaymentTransactionRepository transactionRepository;
    private final BakongClient bakongClient;
    private final BakongProperties bakongProperties;
    private final TransactionTemplate transactionTemplate;
    private final ObjectProvider<NotificationService> notificationServiceProvider;

    public List<SubscriptionPlan> listPlans() {
        return planRepository.findByActiveTrueOrderByPriceUsdAsc().stream().filter(BillingService::onSale).toList();
    }

    /** There are no API keys yet, so a plan that promises API access must not be sold. Paid subscriptions keep working. */
    private static boolean onSale(SubscriptionPlan plan) {
        return plan.isActive() && !plan.isApiAccess();
    }

    public UserSubscription getActiveSubscription(Long userId) {
        if (userId == null) {
            return null;
        }
        return subscriptionRepository.findTopByUserIdAndStatusOrderByExpiresAtDesc(userId, "ACTIVE")
                .filter(s -> s.getExpiresAt().isAfter(OffsetDateTime.now()))
                .orElse(null);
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
        if (!onSale(plan)) {
            throw ApiException.badRequest("This plan is not on sale");
        }

        String billNumber = "CW-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String currency = bakongProperties.getCurrency().trim().toUpperCase(java.util.Locale.ROOT);
        if (!List.of("USD", "KHR").contains(currency)) throw ApiException.serviceUnavailable("Unsupported currency");
        double baseUsd = bakongProperties.isTestMode() ? bakongProperties.getTestPrice() : plan.getPriceUsd();
        double amount = "KHR".equalsIgnoreCase(currency) ? Math.round(baseUsd * 4100.0) : baseUsd;

        String khqr = bakongClient.generateKhqr(amount, currency, billNumber);
        String md5 = bakongClient.md5Hex(khqr);

        OffsetDateTime now = OffsetDateTime.now();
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
                .build());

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
                tx.getExpiresAt()
        );
    }

    public PaymentStatusDto verifyPayment(Long userId, String md5) {
        PaymentTransaction tx = transactionRepository.findByMd5AndUserId(md5.trim(), userId)
                .orElseThrow(() -> ApiException.notFound("Payment transaction not found for md5=" + md5));

        if ("PAID".equals(tx.getStatus())) {
            return new PaymentStatusDto(tx.getMd5(), tx.getPlanCode(), "PAID", true, tx.getPaidAt(), tx.getExpiresAt(), "Payment already verified.");
        }

        if (!"PENDING".equals(tx.getStatus())) return statusOf(tx);
        if (!tx.getExpiresAt().isAfter(OffsetDateTime.now())) {
            transactionTemplate.executeWithoutResult(status -> transactionRepository.expirePending(tx.getId()));
            return reload(tx);
        }

        if (bakongProperties.isMockMode()) return activate(tx, "{\"mock\":true}");

        // Perform external Bakong HTTP call outside any database transaction
        JsonNode bakongRes = bakongClient.checkTransactionByMd5(tx.getMd5());
        if (bakongRes == null) {
            return new PaymentStatusDto(tx.getMd5(), tx.getPlanCode(), "PENDING", false, null, tx.getExpiresAt(),
                    "Waiting for payment (set BAKONG_ENABLED=true and BAKONG_TOKEN to verify live with Bakong).");
        }

        if (bakongRes.path("responseCode").isIntegralNumber() && bakongRes.path("responseCode").asInt() == 0) {
            if (!matchesPayment(tx, bakongRes.path("data"), bakongProperties.getAccountId())) {
                return new PaymentStatusDto(tx.getMd5(), tx.getPlanCode(), "FAILED", false, null, tx.getExpiresAt(),
                        "Payment details missing or inconsistent.");
            }
            return activate(tx, bakongRes.toString());
        }

        return new PaymentStatusDto(tx.getMd5(), tx.getPlanCode(), "PENDING", false, null, tx.getExpiresAt(),
                bakongRes.path("responseMessage").asString("Payment not received yet."));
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
                subscriptionRepository.save(UserSubscription.builder()
                        .userId(tx.getUserId()).planCode(plan.getCode()).status("ACTIVE")
                        .startsAt(now).expiresAt(now.plusDays(plan.getDurationDays())).createdAt(now).build());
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
