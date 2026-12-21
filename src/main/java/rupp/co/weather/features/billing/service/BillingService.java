package rupp.co.weather.features.billing.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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

    public List<SubscriptionPlan> listPlans() {
        return planRepository.findByActiveTrueOrderByPriceUsdAsc();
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
        String code = req.planCode().trim().toUpperCase();
        SubscriptionPlan plan = planRepository.findById(code)
                .orElseThrow(() -> ApiException.notFound("Plan not found: " + code));
        if (plan.getPriceUsd() <= 0) {
            throw ApiException.badRequest("FREE plan does not require KHQR checkout");
        }

        String billNumber = "CW-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String currency = bakongProperties.getCurrency();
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

        if (tx.getExpiresAt().isBefore(OffsetDateTime.now())) {
            tx.setStatus("EXPIRED");
            transactionRepository.save(tx);
            return new PaymentStatusDto(tx.getMd5(), tx.getPlanCode(), "EXPIRED", false, null, tx.getExpiresAt(), "KHQR code has expired. Please create a new checkout.");
        }

        if (bakongProperties.isMockMode()) {
            OffsetDateTime now = OffsetDateTime.now();
            Boolean newlyActivated = transactionTemplate.execute(status -> {
                int updated = transactionRepository.markPaidIfPending(tx.getMd5(), userId, now, "{\"mock\":true}");
                if (updated == 1) {
                    SubscriptionPlan plan = planRepository.findById(tx.getPlanCode()).orElseThrow();
                    subscriptionRepository.save(UserSubscription.builder()
                            .userId(userId)
                            .planCode(plan.getCode())
                            .status("ACTIVE")
                            .startsAt(now)
                            .expiresAt(now.plusDays(plan.getDurationDays()))
                            .createdAt(now)
                            .build());
                    return true;
                }
                return false;
            });
            String msg = Boolean.TRUE.equals(newlyActivated)
                    ? "Mock payment confirmed! Subscription activated."
                    : "Payment already verified.";
            return new PaymentStatusDto(tx.getMd5(), tx.getPlanCode(), "PAID", true, now, tx.getExpiresAt(), msg);
        }

        // Perform external Bakong HTTP call outside any database transaction
        JsonNode bakongRes = bakongClient.checkTransactionByMd5(tx.getMd5());
        if (bakongRes == null) {
            return new PaymentStatusDto(tx.getMd5(), tx.getPlanCode(), "PENDING", false, null, tx.getExpiresAt(),
                    "Waiting for payment (set BAKONG_ENABLED=true and BAKONG_TOKEN to verify live with Bakong).");
        }

        int responseCode = bakongRes.path("responseCode").asInt(-1);
        if (responseCode == 0) {
            JsonNode data = bakongRes.path("data");
            if (data.has("amount") && data.get("amount").isNumber()) {
                double paidAmount = data.get("amount").asDouble();
                if (Math.abs(paidAmount - tx.getAmount()) > 0.01) {
                    log.warn("Bakong amount mismatch for md5={}: expected={}, got={}", tx.getMd5(), tx.getAmount(), paidAmount);
                    return new PaymentStatusDto(tx.getMd5(), tx.getPlanCode(), "FAILED", false, null, tx.getExpiresAt(),
                            "Paid amount does not match expected plan price.");
                }
            }
            if (data.has("currency") && !data.get("currency").isNull()) {
                String paidCurrency = data.get("currency").asString();
                if (!tx.getCurrency().equalsIgnoreCase(paidCurrency)) {
                    log.warn("Bakong currency mismatch for md5={}: expected={}, got={}", tx.getMd5(), tx.getCurrency(), paidCurrency);
                    return new PaymentStatusDto(tx.getMd5(), tx.getPlanCode(), "FAILED", false, null, tx.getExpiresAt(),
                            "Paid currency does not match expected currency.");
                }
            }

            OffsetDateTime now = OffsetDateTime.now();
            Boolean newlyActivated = transactionTemplate.execute(status -> {
                int updated = transactionRepository.markPaidIfPending(tx.getMd5(), userId, now, bakongRes.toString());
                if (updated == 1) {
                    SubscriptionPlan plan = planRepository.findById(tx.getPlanCode()).orElseThrow();
                    subscriptionRepository.save(UserSubscription.builder()
                            .userId(userId)
                            .planCode(plan.getCode())
                            .status("ACTIVE")
                            .startsAt(now)
                            .expiresAt(now.plusDays(plan.getDurationDays()))
                            .createdAt(now)
                            .build());
                    return true;
                }
                return false;
            });

            String msg = Boolean.TRUE.equals(newlyActivated)
                    ? "Payment confirmed! Subscription activated."
                    : "Payment already verified.";
            return new PaymentStatusDto(tx.getMd5(), tx.getPlanCode(), "PAID", true, now, tx.getExpiresAt(), msg);
        }

        tx.setBakongResponse(bakongRes.toString());
        transactionRepository.save(tx);
        return new PaymentStatusDto(tx.getMd5(), tx.getPlanCode(), "PENDING", false, null, tx.getExpiresAt(),
                bakongRes.path("responseMessage").asString("Payment not received yet."));
    }
}
