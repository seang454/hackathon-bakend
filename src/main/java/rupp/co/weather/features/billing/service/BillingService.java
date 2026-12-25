package rupp.co.weather.features.billing.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Limit;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpClientErrorException;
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

import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class BillingService {

    private static final List<String> CHECKED_STATUSES = List.of("PENDING", "EXPIRED");
    /** Bakong's own maximum for one request. */
    private static final int CHECK_BATCH = 50;
    private static final int BUYER_CHECKS = 25;
    /** Seconds after checkout when Bakong is asked. The QR code ends after 300. After a day: once a day. */
    private static final int[] CHECK_AT = {15, 30, 50, 75, 105, 150, 210, 300, 420, 900, 3600, 21600, 86400};
    private static final int CHECK_DAYS = 30;
    /** Messages to the administrators about one buyer in 24 hours. */
    private static final int MESSAGES_PER_BUYER = 3;

    private final SubscriptionPlanRepository planRepository;
    private final UserSubscriptionRepository subscriptionRepository;
    private final PaymentTransactionRepository transactionRepository;
    private final BakongClient bakongClient;
    private final BakongProperties bakongProperties;
    private final TransactionTemplate transactionTemplate;
    private final ObjectProvider<NotificationService> notificationServiceProvider;
    private final BakongBudget budget;
    /** Turned off for this run of the server when the list address does not work. */
    private volatile boolean listWorks = true;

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
        OffsetDateTime now = OffsetDateTime.now();
        // A payment for this plan is being looked for. Showing it again keeps the buyer from paying twice.
        var lookedFor = transactionRepository.findFirstByUserIdAndPlanCodeAndStatusAndExpiresAtAfterAndBuyerPaidAtIsNotNull(
                userId, plan.getCode(), "PENDING", now);
        if (lookedFor.isPresent()) return checkoutOf(lookedFor.get());

        String billNumber = "CW-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String currency = bakongProperties.getCurrency().trim().toUpperCase(java.util.Locale.ROOT);
        if (!List.of("USD", "KHR").contains(currency)) throw ApiException.serviceUnavailable("Unsupported currency");
        double baseUsd = bakongProperties.isTestMode() ? bakongProperties.getTestPrice() : plan.getPriceUsd();
        double amount = "KHR".equalsIgnoreCase(currency) ? Math.round(baseUsd * 4100.0) : baseUsd;

        String khqr = bakongClient.generateKhqr(amount, currency, billNumber, now.toInstant(), qrEnd(now).toInstant());
        String md5 = bakongClient.md5Hex(khqr);
        if (!bakongProperties.isMockMode()) seeIfLimitIsOver(md5);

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
                .nextCheckAt(nextCheck(now, now))
                .build());

        return checkoutOf(tx);
    }

    public List<CheckoutResponseDto> listPendingPayments(Long userId) {
        return transactionRepository.findByUserIdAndStatusAndExpiresAtAfterOrderByCreatedAtDesc(
                userId, "PENDING", OffsetDateTime.now(), Limit.of(3)).stream().map(this::checkoutOf).toList();
    }

    /** After a reached limit, one request finds out if it is over, so the buyer knows who will confirm the payment. */
    private void seeIfLimitIsOver(String newMd5) {
        if (!budget.limitReached() || !budget.take(true)) return;
        try {
            requireClear(bakongClient.checkTransactionByMd5(newMd5));
            budget.answered();
        } catch (RuntimeException ex) {
            // Still blocked, or no answer: the last thing Bakong said was that the limit is reached.
            budget.pause(isLimit(ex) ? Duration.ofHours(1) : Duration.ofMinutes(2), true);
        }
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
                qrEnd(tx.getCreatedAt()),
                tx.getCreatedAt(),
                "PENDING".equals(tx.getStatus()) ? notice() : null,
                tx.getBuyerPaidAt()
        );
    }

    private OffsetDateTime qrEnd(OffsetDateTime createdAt) {
        return createdAt.plusMinutes(Math.max(1, bakongProperties.getQrExpirationMinutes()));
    }

    /** The page calls this every few seconds. It reads our own database; Bakong is asked only when a check is due. */
    public PaymentStatusDto verifyPayment(Long userId, String md5, boolean buyerAsked) {
        PaymentTransaction tx = own(userId, md5);
        if (!CHECKED_STATUSES.contains(tx.getStatus())) return statusOf(tx);
        if (bakongProperties.isMockMode() && "PENDING".equals(tx.getStatus())) return activate(tx, "{\"mock\":true}");
        PaymentStatusDto asked = askBakong(tx, buyerAsked);
        if (asked != null) return asked;
        // Bakong cannot say if the money arrived, so a person is asked to look for it. This never starts a plan.
        if (buyerAsked && budget.closed()) {
            transactionTemplate.executeWithoutResult(status -> transactionRepository.buyerSaysPaid(tx.getId(), OffsetDateTime.now()));
        }
        return reload(tx);
    }

    /** Asks the administrators to look for the money of buyers who say they have paid while Bakong gives no answer. */
    public void tellAdministrators() {
        NotificationService notifier = notificationServiceProvider.getIfAvailable();
        if (notifier == null) return;
        OffsetDateTime now = OffsetDateTime.now();
        // A reached limit lasts for hours. A short interruption is over before a person could help.
        OffsetDateTime newest = notice() != null ? now : now.minusMinutes(3);
        for (int i = 0; i < CHECK_BATCH; i++) {
            var next = transactionRepository.findToTell(now.minusDays(1), newest, MESSAGES_PER_BUYER, Limit.of(1));
            if (next.isEmpty()) return;
            PaymentTransaction tx = next.getFirst();
            Integer claimed = transactionTemplate.execute(status -> transactionRepository.claimTelling(tx.getId(), now));
            if (claimed == null || claimed == 0) continue;
            SubscriptionPlan plan = planRepository.findById(tx.getPlanCode()).orElseThrow();
            String amount = String.format(Locale.ROOT, "KHR".equals(tx.getCurrency()) ? "%.0f %s" : "%.2f %s", tx.getAmount(), tx.getCurrency());
            if (!notifier.notifyPaymentToCheck(tx.getId(), tx.getUserId(), plan.getNameEn(), plan.getNameKh(), amount,
                    tx.getCreatedAt(), tx.getBuyerPaidAt())) {
                transactionTemplate.executeWithoutResult(status -> transactionRepository.tellAgain(tx.getId()));
                return;
            }
        }
    }

    /** Asks Bakong first if possible, so a payment that was already made starts the plan and is not lost. */
    public PaymentStatusDto cancelPayment(Long userId, String md5) {
        PaymentTransaction tx = own(userId, md5);
        if (!"PENDING".equals(tx.getStatus())) return statusOf(tx);
        PaymentStatusDto checked = askBakong(tx, true);
        // PAID, or paid with other details: that one needs a person to look at it.
        if (checked != null && !"PENDING".equals(checked.status())) return checked;
        transactionTemplate.executeWithoutResult(status ->
                transactionRepository.cancelPending(tx.getId(), OffsetDateTime.now().plusMinutes(1)));
        return reload(tx);
    }

    private PaymentTransaction own(Long userId, String md5) {
        return transactionRepository.findByMd5AndUserId(md5.trim(), userId)
                .orElseThrow(() -> ApiException.notFound("Payment transaction not found for md5=" + md5));
    }

    /**
     * An administrator saw the money in the shop's account. Works for a cancelled or ended payment too.
     * Bakong is not asked, so this also helps while its daily limit is reached.
     */
    public void confirmByAdmin(long adminId, long paymentId) {
        PaymentTransaction tx = transactionRepository.findById(paymentId)
                .orElseThrow(() -> ApiException.notFound("Payment not found"));
        if (!startPlan(tx, "{\"confirmedByAdmin\":true}", adminId)) {
            throw new ApiException(HttpStatus.CONFLICT, "This payment is already confirmed");
        }
        log.info("Payment {} was confirmed by administrator {}", paymentId, adminId);
    }

    /** Finds payments whose buyer closed the page. One request covers all of them. */
    public void checkUnfinishedPayments() {
        if (bakongProperties.isMockMode()) return;
        OffsetDateTime now = OffsetDateTime.now();
        transactionRepository.findDueForCheck(now, now.minusDays(CHECK_DAYS), Limit.of(1)).forEach(tx -> askBakong(tx, false));
    }

    /**
     * Asks about this payment, and about every other open payment in the same request.
     * Returns null when Bakong was not asked or gave no clear answer. Nothing is closed then and it is tried again.
     */
    private PaymentStatusDto askBakong(PaymentTransaction tx, boolean buyerAsked) {
        if (!bakongProperties.isEnabled() || bakongProperties.getToken() == null || bakongProperties.getToken().isBlank()) return null;
        OffsetDateTime now = OffsetDateTime.now();
        // The row is claimed and the request is counted together, so several pods never ask twice.
        Boolean allowed = transactionTemplate.execute(status -> {
            OffsetDateTime next = nextCheck(tx.getCreatedAt(), now);
            boolean young = tx.getCreatedAt().plusMinutes(10).isAfter(now);
            int claimed = transactionRepository.claimCheck(tx.getId(), now, next);
            if (claimed == 0 && buyerAsked) claimed = transactionRepository.claimForBuyer(
                    tx.getId(), now, now.minusSeconds(young ? 20 : 600), BUYER_CHECKS, next);
            if (claimed == 1 && budget.take(buyerAsked)) return true;
            if (claimed == 0 && buyerAsked && young && tx.getCheckCount() < BUYER_CHECKS && tx.getLastCheckedAt() != null) {
                // Asked a moment ago. Check again soon instead of leaving the buyer's press without effect.
                transactionRepository.checkSooner(tx.getId(), tx.getLastCheckedAt().plusSeconds(20));
                return false;
            }
            status.setRollbackOnly();
            return false;
        });
        if (!Boolean.TRUE.equals(allowed)) return null;

        Map<PaymentTransaction, JsonNode> answers = new LinkedHashMap<>();
        try {
            if (listWorks) {
                for (PaymentTransaction open : transactionRepository.findOpen(now.minusDays(CHECK_DAYS), Limit.of(CHECK_BATCH))) {
                    if (!open.getId().equals(tx.getId()) && answers.size() < CHECK_BATCH - 1) answers.put(open, null);
                }
            }
            answers.put(tx, null);
            // Outside any database transaction: Bakong may be slow.
            if (answers.size() == 1 || !askForList(answers)) {
                answers.clear();
                answers.put(tx, requireClear(bakongClient.checkTransactionByMd5(tx.getMd5())));
            }
        } catch (RuntimeException ex) {
            boolean limit = isLimit(ex);
            log.warn("No answer from Bakong about payment {}: {}", tx.getId(), limit ? "daily limit reached" : ex.getClass().getSimpleName());
            budget.pause(limit ? Duration.ofHours(1) : Duration.ofMinutes(2), limit);
            transactionTemplate.executeWithoutResult(status -> transactionRepository.planCheck(tx.getId(), now));
            return null;
        }
        budget.answered();
        PaymentStatusDto result = null;
        for (var answer : answers.entrySet()) {
            PaymentTransaction open = answer.getKey();
            PaymentStatusDto settled = settle(open, answer.getValue());
            if (open == tx) result = settled;
            else transactionTemplate.executeWithoutResult(status ->
                    transactionRepository.planCheck(open.getId(), nextCheck(open.getCreatedAt(), now)));
        }
        return result;
    }

    /** False when the list address does not work here, for example behind a relay that does not know it. */
    private boolean askForList(Map<PaymentTransaction, JsonNode> answers) {
        JsonNode list;
        try {
            list = bakongClient.checkTransactionsByMd5(answers.keySet().stream().map(PaymentTransaction::getMd5).toList());
        } catch (HttpClientErrorException.TooManyRequests ex) {
            throw ex;
        } catch (HttpClientErrorException ex) {
            list = null;
        }
        if (list != null && isLimit(list)) throw new BankLimit();
        if (list == null || !list.path("data").isArray()) {
            log.warn("Bakong's list check does not work here. Payments are checked one by one.");
            listWorks = false;
            budget.addOne();
            return false;
        }
        Map<String, JsonNode> byMd5 = new HashMap<>();
        list.path("data").forEach(row -> byMd5.put(row.path("md5").asString(""), row));
        answers.replaceAll((open, none) -> byMd5.get(open.getMd5()));
        answers.values().removeIf(Objects::isNull);
        return true;
    }

    private static JsonNode requireClear(JsonNode answer) {
        if (answer != null && isLimit(answer)) throw new BankLimit();
        if (!paid(answer) && !notPaid(answer)) throw new IllegalStateException("unclear answer");
        return answer;
    }

    private static boolean isLimit(JsonNode answer) {
        return answer.path("responseCode").asInt(-1) != 0
                && answer.path("responseMessage").asString("").toLowerCase(Locale.ROOT).contains("limit");
    }

    private static boolean isLimit(RuntimeException ex) {
        return ex instanceof BankLimit || ex instanceof HttpClientErrorException http
                && (http.getStatusCode().value() == 429 || http.getResponseBodyAsString().toLowerCase(Locale.ROOT).contains("request limit"));
    }

    private static final class BankLimit extends RuntimeException {
    }

    private PaymentStatusDto settle(PaymentTransaction tx, JsonNode answer) {
        if (paid(answer)) {
            if (matchesPayment(tx, answer.path("data"), bakongProperties.getAccountId())) return activate(tx, answer.toString());
            log.error("Bakong reports payment {} as paid, but the details do not match. It needs a manual check.", tx.getId());
            return new PaymentStatusDto(tx.getMd5(), tx.getPlanCode(), "FAILED", false, null, tx.getExpiresAt(),
                    "Payment details missing or inconsistent.", null, null);
        }
        if (tx.getBuyerPaidAt() != null && notPaid(answer)) {
            transactionTemplate.executeWithoutResult(status -> transactionRepository.nothingToLookFor(tx.getId()));
        }
        // Only a clear "not paid" may close a payment.
        if ("PENDING".equals(tx.getStatus()) && notPaid(answer) && !tx.getExpiresAt().isAfter(OffsetDateTime.now())) {
            transactionTemplate.executeWithoutResult(status -> transactionRepository.expirePending(tx.getId()));
        }
        return reload(tx);
    }

    /** One payment has a responseCode; a row of a list has a status. */
    private static boolean paid(JsonNode answer) {
        return answer != null && ("SUCCESS".equals(answer.path("status").asString(""))
                || answer.path("responseCode").isIntegralNumber() && answer.path("responseCode").asInt() == 0);
    }

    /** Bakong answers responseCode 1 with errorCode 1 (transaction not found) or 3 (transaction failed). */
    private static boolean notPaid(JsonNode answer) {
        if (answer == null) return false;
        if ("NOT_FOUND".equals(answer.path("status").asString(""))) return true;
        int error = answer.path("errorCode").asInt(-1);
        return answer.path("responseCode").asInt(-1) == 1 && (error == 1 || error == 3);
    }

    /** Often while the QR code can be paid, then less. The server stops {@value #CHECK_DAYS} days after checkout. */
    static OffsetDateTime nextCheck(OffsetDateTime createdAt, OffsetDateTime now) {
        for (int seconds : CHECK_AT) {
            if (createdAt.plusSeconds(seconds).isAfter(now.plusSeconds(5))) return createdAt.plusSeconds(seconds);
        }
        return now.plusDays(1);
    }

    static boolean matchesPayment(PaymentTransaction tx, JsonNode data, String merchant) {
        JsonNode amount = data.path("amount");
        return merchant != null && !merchant.isBlank() && merchant.trim().equals(data.path("toAccountId").asString(""))
                && tx.getCurrency().equalsIgnoreCase(data.path("currency").asString(""))
                && tx.getAmount() > 0 && sameAmount(amount, tx.getAmount());
    }

    /** Bakong's document calls the amount text but shows a number. */
    private static boolean sameAmount(JsonNode amount, double expected) {
        if (!amount.isNumber() && !amount.isString()) return false;
        try {
            return new BigDecimal(amount.asString()).compareTo(BigDecimal.valueOf(expected)) == 0;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private PaymentStatusDto activate(PaymentTransaction tx, String response) {
        startPlan(tx, response, null);
        return reload(tx);
    }

    /** False when the payment was already paid. The same payment never starts a plan twice. */
    private boolean startPlan(PaymentTransaction tx, String response, Long confirmedBy) {
        final SubscriptionPlan[] activatedPlan = new SubscriptionPlan[1];
        transactionTemplate.executeWithoutResult(status -> {
            OffsetDateTime now = OffsetDateTime.now();
            if (transactionRepository.markPaidIfPending(tx.getMd5(), tx.getUserId(), now, response, confirmedBy) == 1) {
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
        return activatedPlan[0] != null;
    }

    private PaymentStatusDto reload(PaymentTransaction tx) {
        return statusOf(transactionRepository.findByMd5AndUserId(tx.getMd5(), tx.getUserId()).orElseThrow());
    }

    private PaymentStatusDto statusOf(PaymentTransaction tx) {
        boolean paid = "PAID".equals(tx.getStatus());
        return new PaymentStatusDto(tx.getMd5(), tx.getPlanCode(), tx.getStatus(), paid, tx.getPaidAt(),
                tx.getExpiresAt(), paid ? "Payment verified." : "Payment status: " + tx.getStatus(),
                paid ? null : notice(), paid ? null : tx.getBuyerPaidAt());
    }

    private String notice() {
        return budget.limitReached() || budget.usedUp() ? "BANK_LIMIT" : null;
    }
}
