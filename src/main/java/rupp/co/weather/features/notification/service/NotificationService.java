package rupp.co.weather.features.notification.service;

import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailParseException;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import rupp.co.weather.common.cleaning.DataCleaner;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.alerts.domain.WeatherAlert;
import rupp.co.weather.features.alerts.repository.WeatherAlertRepository;
import rupp.co.weather.features.alerts.safety.AlertDeliveryPolicy;
import rupp.co.weather.features.alerts.safety.AlertLocationResolver;
import rupp.co.weather.features.alerts.safety.AlertMessageRenderer;
import rupp.co.weather.features.alerts.safety.AlertSuppressionReason;
import rupp.co.weather.features.auth.domain.User;
import rupp.co.weather.features.auth.repository.UserRepository;
import rupp.co.weather.features.notification.client.TelegramBotClient;
import rupp.co.weather.features.notification.config.MailNotificationProperties;
import rupp.co.weather.features.notification.domain.NotificationEvent;
import rupp.co.weather.features.notification.domain.NotificationLog;
import rupp.co.weather.features.notification.domain.NotificationSubscription;
import rupp.co.weather.features.notification.dto.SubscriptionRequestDto;
import rupp.co.weather.features.notification.repository.NotificationLogRepository;
import rupp.co.weather.features.notification.repository.NotificationSubscriptionRepository;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Manages Telegram & Email subscriptions and sends queued alerts. Whether an alert may be sent is decided by
 * {@link AlertDeliveryPolicy}; what it says comes from {@link AlertMessageRenderer}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {

    private static final int MAX_ATTEMPTS = 4;

    private final NotificationSubscriptionRepository subscriptionRepository;
    private final NotificationLogRepository logRepository;
    private final UserRepository userRepository;
    private final TelegramBotClient telegramBotClient;
    private final ObjectProvider<JavaMailSender> mailSenderProvider;
    private final MailNotificationProperties mailProperties;
    private final JdbcTemplate jdbc;
    private final AlertLocationResolver locations;
    private final WeatherAlertRepository alerts;
    private final AlertDeliveryPolicy deliveryPolicy;

    public NotificationSubscription subscribe(Long userId, SubscriptionRequestDto req) {
        String channel = req.channel().trim().toUpperCase();
        if (!channel.equals("TELEGRAM") && !channel.equals("EMAIL")) {
            throw ApiException.badRequest("Channel must be TELEGRAM or EMAIL");
        }
        String code = DataCleaner.normalizeAdminCode(req.locationCode());
        if (code == null) {
            throw ApiException.badRequest("Invalid locationCode: " + req.locationCode());
        }
        String lang = (req.language() == null || req.language().isBlank()) ? "km" : req.language().trim().toLowerCase();

        String target = "EMAIL".equals(channel) ? req.target().trim().toLowerCase() : req.target().trim();
        validateTarget(channel, target);
        if (!lang.equals("km") && !lang.equals("en")) {
            throw ApiException.badRequest("Language must be km or en");
        }

        // Enforce strictly 1 verified Email and 1 verified Telegram per account (no unverified hijacking)
        if (userId != null) {
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> ApiException.notFound("User not found"));
            if ("EMAIL".equals(channel)) {
                if (user.getEmail() == null || user.getEmail().isBlank()) {
                    throw new ApiException(HttpStatus.FORBIDDEN,
                            "Please link and verify your email via Google Sign-In before enabling Email alerts.");
                }
                if (!Boolean.TRUE.equals(user.getEmailVerified())) {
                    throw new ApiException(HttpStatus.FORBIDDEN,
                            "Please confirm your email address first. · សូមបញ្ជាក់អ៊ីមែលរបស់អ្នកជាមុនសិន។");
                }
                if (!user.getEmail().equalsIgnoreCase(target)) {
                    throw new ApiException(HttpStatus.CONFLICT,
                            "Only one email address is allowed per account. Please use your linked email.");
                }
                var emailOwner = userRepository.findByEmailIgnoreCase(target);
                if (emailOwner.isPresent() && !emailOwner.get().getId().equals(userId)) {
                    throw new ApiException(HttpStatus.CONFLICT,
                            "This email address is already linked to another account.");
                }
                // Deactivate any stale/orphaned subscription rows left on other accounts for this verified owner's email
                jdbc.update(
                        "UPDATE notification_subscriptions SET active = false WHERE channel = 'EMAIL' AND lower(target) = lower(?) AND user_id <> ? AND active = true",
                        target, userId
                );
            } else {
                if (user.getTelegramChatId() == null || user.getTelegramChatId().isBlank()) {
                    throw new ApiException(HttpStatus.FORBIDDEN,
                            "Please connect your Telegram account via @CambodiaWeatherAlertBot before enabling Telegram alerts.");
                }
                if (!user.getTelegramChatId().equals(target)) {
                    throw new ApiException(HttpStatus.CONFLICT,
                            "Only one Telegram account is allowed per account. Please use your linked Telegram.");
                }
                var tgOwner = userRepository.findByTelegramChatId(target);
                if (tgOwner.isPresent() && !tgOwner.get().getId().equals(userId)) {
                    throw new ApiException(HttpStatus.CONFLICT,
                            "This Telegram account is already linked to another user.");
                }
                // Deactivate any stale/orphaned subscription rows left on other accounts for this verified owner's Telegram
                jdbc.update(
                        "UPDATE notification_subscriptions SET active = false WHERE channel = 'TELEGRAM' AND target = ? AND user_id <> ? AND active = true",
                        target, userId
                );
            }

            List<NotificationSubscription> existingSubs = subscriptionRepository.findByUserIdAndActiveTrueOrderByCreatedAtDesc(userId);
            for (NotificationSubscription existing : existingSubs) {
                if (channel.equalsIgnoreCase(existing.getChannel())) {
                    if (!existing.getTarget().equalsIgnoreCase(target)) {
                        throw new ApiException(HttpStatus.CONFLICT,
                                "EMAIL".equals(channel)
                                        ? "Only one email address is allowed per account."
                                        : "Only one Telegram account is allowed per account.");
                    }
                    if (code.equals(existing.getLocationCode())) {
                        return existing;
                    }
                }
            }
        }

        // Without a real place name no alert could ever be delivered, so refuse now instead of failing silently later.
        var place = locations.resolve(code).orElseThrow(() -> ApiException.badRequest("Unknown location"));

        NotificationSubscription saved = subscriptionRepository.save(NotificationSubscription.builder()
                .userId(userId)
                .locationCode(code)
                .channel(channel)
                .target(target)
                .language(lang)
                .active(true)
                .createdAt(OffsetDateTime.now())
                .build());

        recordEvent(saved, NotificationEvent.SUBSCRIPTION_CONNECTED, "en".equals(lang)
                ? "%s alerts connected for %s. No warning has been sent.".formatted(channelName(channel), place.nameEn())
                : "បានភ្ជាប់ការជូនដំណឹងតាម %s សម្រាប់ %s។ មិនទាន់មានការព្រមានណាមួយត្រូវបានផ្ញើទេ។".formatted(channelName(channel), place.nameKh()));

        return saved;
    }

    /** Sends a system confirmation notification when a user activates or upgrades a Bakong KHQR plan. */
    public void notifyPlanActivated(Long userId, String planNameEn, String planNameKh, int dailyAiLimit) {
        if (userId == null) return;
        try {
            List<NotificationSubscription> subs = subscriptionRepository.findByUserIdAndActiveTrueOrderByCreatedAtDesc(userId);
            if (subs.isEmpty()) return;
            NotificationSubscription primary = subs.getFirst();
            boolean en = "en".equalsIgnoreCase(primary.getLanguage());
            String heading = en ? "Your plan is active" : "គម្រោងរបស់អ្នកដំណើរការហើយ";
            List<String> lines = en
                    ? List.of("Your %s plan is now active, with %d AI questions each day.".formatted(planNameEn, dailyAiLimit),
                    "Save a location with its crop in your profile to get farm reminders and the 6:30 AM briefing.")
                    : List.of("គម្រោង %s របស់អ្នកបានដំណើរការហើយ ដោយមាន %d សំណួរ AI ក្នុងមួយថ្ងៃ។".formatted(planNameKh, dailyAiLimit),
                    "សូមរក្សាទុកទីតាំង និងដំណាំក្នុងគណនីរបស់អ្នក ដើម្បីទទួលការរំលឹកកសិកម្ម និងសង្ខេបអាកាសធាតុម៉ោង 06:30 ព្រឹក។");
            String plain = "✅ " + heading + "\n\n" + String.join("\n", lines);
            Attempt attempt = attempt(primary.getChannel(), primary.getTarget(), "ស្រូវ — " + heading, plain,
                    AlertMessageRenderer.accountHtml(heading, en ? "Account" : "គណនី", lines, en));
            saveLog(primary, null, NotificationEvent.PLAN_ACTIVATED, attempt.status().name(), attempt.error(), plain);
        } catch (Exception ex) {
            log.warn("Failed sending plan activation notification for user {}: {}", userId, ex.getMessage());
        }
    }

    public List<NotificationSubscription> listActiveSubscriptions(Long userId, boolean isAdmin) {
        if (isAdmin) {
            return subscriptionRepository.findByActiveTrueOrderByCreatedAtDesc();
        }
        return subscriptionRepository.findByUserIdAndActiveTrueOrderByCreatedAtDesc(userId);
    }

    public void unsubscribe(Long userId, boolean isAdmin, Long id) {
        NotificationSubscription sub = subscriptionRepository.findById(id)
                .orElseThrow(() -> ApiException.notFound("Subscription not found: " + id));
        if (!isAdmin && (sub.getUserId() == null || !sub.getUserId().equals(userId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You do not have permission to remove this subscription");
        }
        sub.setActive(false);
        subscriptionRepository.save(sub);
        String placeName = locations.resolve(sub.getLocationCode())
                .map(p -> p.name("en".equalsIgnoreCase(sub.getLanguage()))).orElse("–");
        recordEvent(sub, NotificationEvent.SUBSCRIPTION_DISCONNECTED, "en".equalsIgnoreCase(sub.getLanguage())
                ? "%s alerts disconnected for %s.".formatted(channelName(sub.getChannel()), placeName)
                : "បានផ្ដាច់ការជូនដំណឹងតាម %s សម្រាប់ %s។".formatted(channelName(sub.getChannel()), placeName));

        // Never remove user.email from the database so Email/Password & Google login always
        // return to the same account. Only unlink telegramChatId if another login method exists.
        Long ownerId = sub.getUserId();
        if (ownerId != null && "TELEGRAM".equalsIgnoreCase(sub.getChannel())) {
            boolean stillHasTg = subscriptionRepository.findByUserIdAndActiveTrueOrderByCreatedAtDesc(ownerId)
                    .stream()
                    .anyMatch(s -> "TELEGRAM".equalsIgnoreCase(s.getChannel()));
            if (!stillHasTg) {
                userRepository.findById(ownerId).ifPresent(user -> {
                    boolean hasEmail = user.getEmail() != null && !user.getEmail().isBlank();
                    boolean hasPhone = user.getPhone() != null && !user.getPhone().isBlank();
                    boolean hasTg = user.getTelegramChatId() != null && !user.getTelegramChatId().isBlank();

                    if (hasTg && (hasEmail || hasPhone)) {
                        user.setTelegramChatId(null);
                        userRepository.save(user);
                    }
                });
            }
        }
    }

    public List<NotificationLog> getRecentLogs(Long userId, boolean isAdmin) {
        if (isAdmin) {
            return logRepository.findTop50ByOrderBySentAtDesc();
        }
        if (userId == null) {
            return List.of();
        }
        return logRepository.findRecentForUser(userId, PageRequest.of(0, 50));
    }

    /**
     * Works through the queue one delivery at a time; SKIP LOCKED keeps other instances off the same row.
     * An alert whose AI explanation is still being written waits, but only until explanation_due_at.
     */
    @Scheduled(fixedDelay = 10000)
    public void drainDeliveries() {
        abandonUnconfirmed();
        for (int i = 0; i < 30; i++) {
            var claimed = jdbc.query("""
                    UPDATE alert_deliveries SET state = 'SENDING', due_at = now() + interval '5 minutes', attempts = attempts + 1
                    WHERE id = (SELECT d.id FROM alert_deliveries d WHERE d.state = 'PENDING' AND d.due_at <= now()
                                AND NOT EXISTS (SELECT 1 FROM weather_alerts a WHERE a.id = d.alert_id
                                                AND a.explanation_state IN ('PENDING', 'ASKING') AND a.explanation_due_at > now())
                                ORDER BY d.due_at, d.id LIMIT 1 FOR UPDATE SKIP LOCKED)
                    RETURNING id, alert_id, subscription_id, attempts
                    """, (rs, row) -> new Claim(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getInt(4)));
            if (claimed.isEmpty()) return;
            deliver(claimed.getFirst());
        }
    }

    private record Claim(long id, long alertId, long subscriptionId, int attempt) {
    }

    private void deliver(Claim job) {
        WeatherAlert alert = alerts.findById(job.alertId()).orElse(null);
        NotificationSubscription sub = subscriptionRepository.findById(job.subscriptionId()).orElse(null);
        Optional<AlertSuppressionReason> refused;
        try {
            refused = deliveryPolicy.check(alert, sub, OffsetDateTime.now());
        } catch (RuntimeException undecided) {
            log.warn("alert_delivery_check_failed delivery={} error={}", job.id(), undecided.getClass().getSimpleName());
            refused = Optional.of(AlertSuppressionReason.UNVERIFIED_EVIDENCE);
        }
        if (refused.isPresent()) {
            log.info("alert_delivery_suppressed alert={} subscription={} reason={}", job.alertId(), job.subscriptionId(), refused.get());
            if (sub != null) saveLog(sub, job.alertId(), NotificationEvent.WEATHER_ALERT_SUPPRESSED, "SUPPRESSED", refused.get().name(), "Not sent: " + refused.get());
            finish(job);
            return;
        }

        boolean en = "en".equalsIgnoreCase(sub.getLanguage());
        String plain = AlertMessageRenderer.plainText(alert, en);
        Attempt result = attempt(sub.getChannel(), sub.getTarget(), AlertMessageRenderer.subject(alert, en), plain,
                AlertMessageRenderer.html(alert, en));
        if (result.status() == SendStatus.RETRYABLE && job.attempt() < MAX_ATTEMPTS) {
            jdbc.update("UPDATE alert_deliveries SET state = 'PENDING', due_at = now() + ? * interval '1 minute' WHERE id = ?",
                    1 << (job.attempt() - 1), job.id());
            return;
        }
        NotificationEvent event = switch (result.status()) {
            case SENT -> NotificationEvent.WEATHER_ALERT_SENT;
            case SKIPPED -> NotificationEvent.WEATHER_ALERT_SUPPRESSED;
            default -> NotificationEvent.WEATHER_ALERT_FAILED;
        };
        String status = result.status() == SendStatus.RETRYABLE ? SendStatus.FAILED.name() : result.status().name();
        saveLog(sub, job.alertId(), event, status, result.error(), plain);
        finish(job);
    }

    private void finish(Claim job) {
        jdbc.update("DELETE FROM alert_deliveries WHERE id = ?", job.id());
    }

    /**
     * An instance stopped between handing a message over and recording the answer. It may have been received, so it
     * is recorded as unknown and never sent again.
     */
    private void abandonUnconfirmed() {
        jdbc.update("""
                WITH gone AS (DELETE FROM alert_deliveries WHERE state = 'SENDING' AND due_at <= now() RETURNING subscription_id, alert_id)
                INSERT INTO notification_logs(subscription_id, channel, target, message, status, sent_at, error_message, event_type, user_id, alert_id)
                SELECT s.id, s.channel, s.target, 'Delivery result unknown', 'UNKNOWN', now(), 'INTERRUPTED', 'WEATHER_ALERT_FAILED', s.user_id, gone.alert_id
                FROM gone JOIN notification_subscriptions s ON s.id = gone.subscription_id
                """);
    }

    /** Sends a message that is clearly marked as a test and never looks like a weather warning. */
    public NotificationLog sendDirect(String channel, String target, String subject, String message) {
        String normalized = channel.trim().toUpperCase();
        String to = target.trim();
        validateTarget(normalized, to);
        String plain = "🧪 TEST · សាកល្បង\n" + message + "\nThis is only a test. It is not a weather warning.";
        Attempt result = attempt(normalized, to, "TEST · " + subject, plain, AlertMessageRenderer.accountHtml(
                "TEST · សាកល្បង", "TEST", List.of(message, "This is only a test. It is not a weather warning."), true));
        return logRepository.save(NotificationLog.builder()
                .channel(normalized).target(to).message(plain).status(result.status().name())
                .eventType(NotificationEvent.TEST_NOTIFICATION.name()).sentAt(OffsetDateTime.now()).errorMessage(result.error())
                .build());
    }

    /** RETRYABLE means the provider certainly did not accept the message; UNKNOWN means it might have. */
    enum SendStatus { SENT, SKIPPED, RETRYABLE, FAILED, UNKNOWN }

    record Attempt(SendStatus status, String error) {
    }

    private Attempt attempt(String channel, String target, String subject, String plainText, String htmlBody) {
        try {
            boolean sent = "TELEGRAM".equals(channel) ? telegramBotClient.sendMessage(target, plainText)
                    : sendEmail(target, subject, plainText, htmlBody);
            return new Attempt(sent ? SendStatus.SENT : SendStatus.SKIPPED, sent ? null : "CHANNEL_DISABLED");
        } catch (Exception ex) {
            SendStatus status = classify(ex);
            log.warn("notification_send_failed channel={} outcome={} error={}", channel, status, ex.getClass().getSimpleName());
            return new Attempt(status, ex.getClass().getSimpleName());
        }
    }

    static SendStatus classify(Exception ex) {
        if (ex instanceof HttpClientErrorException http) {
            return http.getStatusCode().value() == 429 ? SendStatus.RETRYABLE : SendStatus.FAILED;
        }
        if (ex instanceof IllegalStateException || ex instanceof MailAuthenticationException
                || ex instanceof MailParseException || ex instanceof MailPreparationException) return SendStatus.FAILED;
        for (Throwable t = ex; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (neverConnected(t)) return SendStatus.RETRYABLE;
        }
        if (ex instanceof MailSendException mail) {
            for (Exception e : mail.getFailedMessages().values()) if (neverConnected(e)) return SendStatus.RETRYABLE;
        }
        return SendStatus.UNKNOWN;
    }

    private static boolean neverConnected(Throwable t) {
        return t instanceof ConnectException || t instanceof UnknownHostException
                || t instanceof java.net.http.HttpConnectTimeoutException
                || "MailConnectException".equals(t.getClass().getSimpleName());
    }

    private void recordEvent(NotificationSubscription sub, NotificationEvent event, String message) {
        try {
            saveLog(sub, null, event, "RECORDED", null, message);
        } catch (RuntimeException ex) {
            log.warn("notification_event_not_recorded event={} error={}", event, ex.getClass().getSimpleName());
        }
    }

    private void saveLog(NotificationSubscription sub, Long alertId, NotificationEvent event, String status, String error, String message) {
        logRepository.save(NotificationLog.builder()
                .subscriptionId(sub.getId()).userId(sub.getUserId()).alertId(alertId)
                .channel(sub.getChannel()).target(sub.getTarget()).message(message)
                .eventType(event.name()).status(status).sentAt(OffsetDateTime.now()).errorMessage(error)
                .build());
    }

    private static String channelName(String channel) {
        return "TELEGRAM".equalsIgnoreCase(channel) ? "Telegram" : "Email";
    }

    private boolean sendEmail(String to, String subject, String plainText, String htmlBody) throws Exception {
        JavaMailSender sender = mailSenderProvider.getIfAvailable();
        if (!mailProperties.isEnabled() || sender == null) {
            log.info("Email disabled or mail sender unavailable — skipping send");
            return false;
        }
        MimeMessage mime = sender.createMimeMessage();
        MimeMessageHelper helper = new MimeMessageHelper(mime, true, StandardCharsets.UTF_8.name());
        helper.setFrom(mailProperties.getFromAddress());
        helper.setTo(to);
        helper.setSubject(subject);
        helper.setText(plainText, htmlBody);
        sender.send(mime);
        return true;
    }

    static void validateTarget(String channel, String target) {
        if (target == null || target.length() > 255 || target.chars().anyMatch(Character::isISOControl)) {
            throw ApiException.badRequest("Invalid destination");
        }
        if ("TELEGRAM".equals(channel)) {
            if (!target.matches("-?[1-9][0-9]{0,18}")) {
                throw ApiException.badRequest("Expected a numeric Telegram chat ID");
            }
        } else {
            try {
                var address = new jakarta.mail.internet.InternetAddress(target, true);
                if (!target.equals(address.getAddress()) || address.isGroup()) {
                    throw ApiException.badRequest("Expected one email address");
                }
                address.validate();
            } catch (jakarta.mail.internet.AddressException e) {
                throw ApiException.badRequest("Invalid email address");
            }
        }
    }
}
