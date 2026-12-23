package rupp.co.weather.features.notification.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import rupp.co.weather.common.cleaning.DataCleaner;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.notification.client.TelegramBotClient;
import rupp.co.weather.features.notification.config.MailNotificationProperties;
import rupp.co.weather.features.notification.domain.NotificationLog;
import rupp.co.weather.features.notification.domain.NotificationSubscription;
import rupp.co.weather.features.notification.dto.SubscriptionRequestDto;
import rupp.co.weather.features.notification.repository.NotificationLogRepository;
import rupp.co.weather.features.notification.repository.NotificationSubscriptionRepository;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * Manages Telegram & Email subscriptions and dispatches weather/flood/farming alerts asynchronously.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {

    private final NotificationSubscriptionRepository subscriptionRepository;
    private final NotificationLogRepository logRepository;
    private final TelegramBotClient telegramBotClient;
    private final ObjectProvider<JavaMailSender> mailSenderProvider;
    private final MailNotificationProperties mailProperties;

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

        validateTarget(channel, req.target().trim());
        if (!lang.equals("km") && !lang.equals("en")) {
            throw ApiException.badRequest("Language must be km or en");
        }
        return subscriptionRepository.save(NotificationSubscription.builder()
                .userId(userId)
                .locationCode(code)
                .channel(channel)
                .target(req.target().trim())
                .language(lang)
                .active(true)
                .createdAt(OffsetDateTime.now())
                .build());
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
    }

    public List<NotificationLog> getRecentLogs() {
        return logRepository.findTop50ByOrderBySentAtDesc();
    }

    private final JdbcTemplate jdbc;

    // Lease one job at a time. A crash after sending may cause a duplicate on retry.
    @Scheduled(fixedDelay = 10000)
    public void drainDeliveries() {
        jdbc.update("""
                DELETE FROM alert_deliveries d USING weather_alerts a
                WHERE a.id = d.alert_id AND a.triggered_at < now() - interval '3 hours'
                """);
        for (int i = 0; i < 30; i++) {
            var jobs = jdbc.queryForList("""
                    UPDATE alert_deliveries SET due_at = now() + interval '5 minutes', attempts = attempts + 1
                    WHERE id = (SELECT id FROM alert_deliveries WHERE due_at <= now()
                                ORDER BY due_at, id LIMIT 1 FOR UPDATE SKIP LOCKED)
                    RETURNING id
                    """, Long.class);
            if (jobs.isEmpty()) return;
            Long id = jobs.getFirst();
            var results = jdbc.query("""
                    SELECT s.id, s.channel, s.target, s.language, a.message_en, a.message_kh, d.attempts
                    FROM alert_deliveries d JOIN notification_subscriptions s ON s.id = d.subscription_id
                    JOIN weather_alerts a ON a.id = d.alert_id JOIN alert_rules r ON r.id = a.rule_id
                    WHERE d.id = ? AND s.active AND r.active AND a.active AND d.attempts <= 4
                      AND s.location_code = r.location_code AND (r.user_id IS NULL OR s.user_id = r.user_id)
                    """, (rs, row) -> new Delivery(rs.getLong(1), rs.getString(2), rs.getString(3),
                            rs.getString(4), rs.getString(5), rs.getString(6), rs.getInt(7)), id);
            if (!results.isEmpty()) {
                Delivery job = results.getFirst();
                String msg = "en".equalsIgnoreCase(job.language()) ? job.en() : job.kh() + "\n\n" + job.en();
                NotificationLog result = deliver(job.subscription(), job.channel(), job.target(), "Cambodia Weather Alert", msg);
                if (retry(result.getStatus(), job.attempt())) {
                    jdbc.update("UPDATE alert_deliveries SET due_at = now() + ? * interval '1 minute' WHERE id = ?",
                            1 << (job.attempt() - 1), id);
                    continue;
                }
            }
            jdbc.update("DELETE FROM alert_deliveries WHERE id = ?", id);
        }
    }

    static boolean retry(String status, int attempt) {
        return !"SENT".equals(status) && attempt < 4;
    }

    private record Delivery(long subscription, String channel, String target, String language,
                            String en, String kh, int attempt) {}

    public NotificationLog sendDirect(String channel, String target, String subject, String message) {
        String normalized = channel.trim().toUpperCase();
        validateTarget(normalized, target.trim());
        return deliver(null, normalized, target.trim(), subject, message);
    }

    private NotificationLog deliver(Long subId, String channel, String target, String subject, String message) {
        String status = "SKIPPED";
        String error = null;
        try {
            if ("TELEGRAM".equals(channel)) {
                boolean sent = telegramBotClient.sendMessage(target, message);
                status = sent ? "SENT" : "SKIPPED";
            } else if ("EMAIL".equals(channel)) {
                boolean sent = sendEmail(target, subject, message);
                status = sent ? "SENT" : "SKIPPED";
            }
        } catch (Exception ex) {
            status = "FAILED";
            error = ex.getClass().getSimpleName();
            log.warn("Failed to deliver {} notification ({})", channel, error);
        }

        return logRepository.save(NotificationLog.builder()
                .subscriptionId(subId)
                .channel(channel)
                .target(target)
                .message(message)
                .status(status)
                .sentAt(OffsetDateTime.now())
                .errorMessage(error)
                .build());
    }

    private boolean sendEmail(String to, String subject, String body) {
        JavaMailSender sender = mailSenderProvider.getIfAvailable();
        if (!mailProperties.isEnabled() || sender == null) {
            log.info("Email disabled or mail sender unavailable — skipping send");
            return false;
        }
        SimpleMailMessage msg = new SimpleMailMessage();
        msg.setFrom(mailProperties.getFromAddress());
        msg.setTo(to);
        msg.setSubject(subject);
        msg.setText(body);
        sender.send(msg);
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
