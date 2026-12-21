package rupp.co.weather.features.notification.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Async;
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

    @Async
    public void notifyLocationSubscribers(String locationCode, String messageEn, String messageKh) {
        List<NotificationSubscription> subs = subscriptionRepository.findByLocationCodeAndActiveTrue(locationCode);
        for (NotificationSubscription sub : subs) {
            String msg = "en".equalsIgnoreCase(sub.getLanguage()) ? messageEn : messageKh + "\n\n" + messageEn;
            deliver(sub.getId(), sub.getChannel(), sub.getTarget(), "Cambodia Weather Alert", msg);
        }
    }

    public NotificationLog sendDirect(String channel, String target, String subject, String message) {
        String normalized = channel.trim().toUpperCase();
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
            error = sanitizeError(ex.getMessage());
            log.warn("Failed to deliver {} notification to {}: {}", channel, target, error);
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
            log.info("Email disabled or mail sender unavailable — skipping send to {}", to);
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

    private String sanitizeError(String raw) {
        if (raw == null) return "Unknown delivery error";
        // Strip Telegram bot token if present in URL inside exception message
        return raw.replaceAll("bot[^/\\s]+", "bot***");
    }
}
