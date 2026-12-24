package rupp.co.weather.features.notification.service;

import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;
import rupp.co.weather.common.cleaning.DataCleaner;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.auth.domain.User;
import rupp.co.weather.features.auth.repository.UserRepository;
import rupp.co.weather.features.notification.client.TelegramBotClient;
import rupp.co.weather.features.notification.config.MailNotificationProperties;
import rupp.co.weather.features.notification.domain.NotificationLog;
import rupp.co.weather.features.notification.domain.NotificationSubscription;
import rupp.co.weather.features.notification.dto.SubscriptionRequestDto;
import rupp.co.weather.features.notification.repository.NotificationLogRepository;
import rupp.co.weather.features.notification.repository.NotificationSubscriptionRepository;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

/**
 * Manages Telegram & Email subscriptions and dispatches structured 3-part
 * weather/flood/farming alerts (Telegram + multipart HTML Email) with quiet-hours protection.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {

    private static final ZoneId CAMBODIA_ZONE = ZoneId.of("Asia/Phnom_Penh");
    private static final String ADVICE_URL = "https://weather-forecast.seang.shop/advice";

    private final NotificationSubscriptionRepository subscriptionRepository;
    private final NotificationLogRepository logRepository;
    private final UserRepository userRepository;
    private final TelegramBotClient telegramBotClient;
    private final ObjectProvider<JavaMailSender> mailSenderProvider;
    private final MailNotificationProperties mailProperties;
    private final JdbcTemplate jdbc;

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
                if (!user.getEmail().equalsIgnoreCase(target)) {
                    throw new ApiException(HttpStatus.CONFLICT,
                            "Only one email address is allowed per account. Please use your linked email.");
                }
                var emailOwner = userRepository.findByEmailIgnoreCase(target);
                if (emailOwner.isPresent() && !emailOwner.get().getId().equals(userId)) {
                    throw new ApiException(HttpStatus.CONFLICT,
                            "This email address is already linked to another account.");
                }
                if (subscriptionRepository.existsByChannelAndTargetIgnoreCaseAndActiveTrueAndUserIdNot(channel, target, userId)) {
                    throw new ApiException(HttpStatus.CONFLICT,
                            "This email address is already linked to another account.");
                }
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
                if (subscriptionRepository.existsByChannelAndTargetIgnoreCaseAndActiveTrueAndUserIdNot(channel, target, userId)) {
                    throw new ApiException(HttpStatus.CONFLICT,
                            "This Telegram account is already linked to another user.");
                }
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

        NotificationSubscription saved = subscriptionRepository.save(NotificationSubscription.builder()
                .userId(userId)
                .locationCode(code)
                .channel(channel)
                .target(target)
                .language(lang)
                .active(true)
                .createdAt(OffsetDateTime.now())
                .build());

        // Record a system notification log so the user immediately sees their connected channel
        try {
            String confirmMsg = "en".equals(lang)
                    ? String.format("%s weather alerts connected for location %s.", channel, code)
                    : String.format("បានភ្ជាប់ការព្រមានអាកាសធាតុតាម %s សម្រាប់ទីតាំង %s រួចរាល់។", channel, code);
            logRepository.save(NotificationLog.builder()
                    .subscriptionId(saved.getId())
                    .channel(channel)
                    .target(saved.getTarget())
                    .message(confirmMsg)
                    .status("SENT")
                    .sentAt(OffsetDateTime.now())
                    .build());
        } catch (Exception ex) {
            log.debug("Skipped system connect log: {}", ex.getMessage());
        }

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
            String happening = en
                    ? String.format("Your %s plan is now active (%d daily AI questions + AI-analyzed weather & crop alerts).", planNameEn, dailyAiLimit)
                    : String.format("គម្រោង %s របស់អ្នកបានបើកដំណើរការហើយ (%d សំណួរ AI/ថ្ងៃ + ការវិភាគការព្រមានអាកាសធាតុ និងដំណាំដោយ AI)។", planNameKh, dailyAiLimit);
            String impact = en
                    ? "You now receive AI-personalized safety & farming alerts, soil irrigation reminders, and 6:30 AM daily briefings."
                    : "ឥឡូវនេះអ្នកទទួលបានការព្រមានសុវត្ថិភាព និងកសិកម្មវិភាគដោយ AI ការរំលឹកស្រោចស្រព និងសង្ខេបអាកាសធាតុពេលព្រឹកម៉ោង ៦:៣០។";
            String solution = en
                    ? "Visit your Profile or Crop Prediction page anytime to manage your saved locations and alerts."
                    : "អ្នកអាចចូលទំព័រគណនី ឬទំព័រព្យាករណ៍ដំណាំគ្រប់ពេល ដើម្បីគ្រប់គ្រងទីតាំង និងការព្រមានរបស់អ្នក។";

            String subject = en ? "Cambodia Weather — Plan Activated" : "អាកាសធាតុកម្ពុជា — បានបើកគម្រោងជោគជ័យ";
            String plain = formatTelegramMessage(en ? "Account Upgrade" : "ការដំឡើងគម្រោង", happening, impact, solution, en, false);
            String html = buildHtmlEmail(en ? "Account Upgrade" : "ការដំឡើងគម្រោង", "ACTIVE", happening, impact, solution, en, false);
            deliver(primary.getId(), primary.getChannel(), primary.getTarget(), subject, plain, html);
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

        // If this user has no other active subscriptions for the same channel, safely unlink
        // that identity from their account ONLY if they still have another login method.
        Long ownerId = sub.getUserId();
        if (ownerId != null) {
            String channel = sub.getChannel();
            boolean stillHasChannel = subscriptionRepository.findByUserIdAndActiveTrueOrderByCreatedAtDesc(ownerId)
                    .stream()
                    .anyMatch(s -> channel.equalsIgnoreCase(s.getChannel()));
            if (!stillHasChannel) {
                userRepository.findById(ownerId).ifPresent(user -> {
                    boolean hasEmail = user.getEmail() != null && !user.getEmail().isBlank();
                    boolean hasPhone = user.getPhone() != null && !user.getPhone().isBlank();
                    boolean hasTg = user.getTelegramChatId() != null && !user.getTelegramChatId().isBlank();

                    if ("TELEGRAM".equalsIgnoreCase(channel) && hasTg && (hasEmail || hasPhone)) {
                        user.setTelegramChatId(null);
                        userRepository.save(user);
                    } else if ("EMAIL".equalsIgnoreCase(channel) && hasEmail && (hasTg || hasPhone)) {
                        user.setEmail(null);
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

    // Lease one job at a time. Supports both manual alert_rules and automated subscription alerts (rule_id IS NULL).
    @Scheduled(fixedDelay = 10000)
    public void drainDeliveries() {
        jdbc.update("""
                DELETE FROM alert_deliveries d USING weather_alerts a
                WHERE a.id = d.alert_id AND a.triggered_at < now() - interval '6 hours'
                """);
        boolean quietNow = isQuietHours(ZonedDateTime.now(CAMBODIA_ZONE));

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
                    SELECT s.id, s.channel, s.target, s.language,
                           a.location_code, a.severity, a.message_en, a.message_kh,
                           a.happening_en, a.happening_kh, a.impact_en, a.impact_kh,
                           a.solution_en, a.solution_kh, a.ai_analyzed, d.attempts
                    FROM alert_deliveries d
                    JOIN notification_subscriptions s ON s.id = d.subscription_id
                    JOIN weather_alerts a ON a.id = d.alert_id
                    LEFT JOIN alert_rules r ON r.id = a.rule_id
                    WHERE d.id = ? AND s.active AND a.active AND d.attempts <= 4
                      AND (a.rule_id IS NULL OR (r.active AND s.location_code = r.location_code AND (r.user_id IS NULL OR s.user_id = r.user_id)))
                    """, (rs, row) -> new Delivery(
                    rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                    rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                    rs.getString(9), rs.getString(10), rs.getString(11), rs.getString(12),
                    rs.getString(13), rs.getString(14), rs.getBoolean(15), rs.getInt(16)
            ), id);

            if (!results.isEmpty()) {
                Delivery job = results.getFirst();
                boolean isExtreme = "EXTREME".equalsIgnoreCase(job.severity());

                // Quiet Hours: suppress non-EXTREME Telegram alerts between 10:00 PM and 6:00 AM ICT
                if (quietNow && "TELEGRAM".equalsIgnoreCase(job.channel()) && !isExtreme) {
                    log.info("Suppressing non-EXTREME Telegram alert during quiet hours (sub={}, loc={})",
                            job.subscription(), job.locationCode());
                    jdbc.update("DELETE FROM alert_deliveries WHERE id = ?", id);
                    continue;
                }

                boolean en = "en".equalsIgnoreCase(job.language());
                String happening = firstNonBlank(en ? job.happeningEn() : job.happeningKh(), en ? job.en() : job.kh());
                String impact = en ? job.impactEn() : job.impactKh();
                String solution = en ? job.solutionEn() : job.solutionKh();

                String plain = formatTelegramMessage(job.locationCode(), happening, impact, solution, en, job.aiAnalyzed());
                String html = buildHtmlEmail(job.locationCode(), job.severity(), happening, impact, solution, en, job.aiAnalyzed());
                String subject = en
                        ? "Cambodia Weather Alert · " + job.locationCode()
                        : "ការព្រមានអាកាសធាតុកម្ពុជា · " + job.locationCode();

                NotificationLog result = deliver(job.subscription(), job.channel(), job.target(), subject, plain, html);
                if (retry(result.getStatus(), job.attempt())) {
                    jdbc.update("UPDATE alert_deliveries SET due_at = now() + ? * interval '1 minute' WHERE id = ?",
                            1 << (job.attempt() - 1), id);
                    continue;
                }
            }
            jdbc.update("DELETE FROM alert_deliveries WHERE id = ?", id);
        }
    }

    static boolean isQuietHours(ZonedDateTime nowCambodia) {
        int hour = nowCambodia.getHour();
        return hour >= 22 || hour < 6;
    }

    static boolean retry(String status, int attempt) {
        return !"SENT".equals(status) && attempt < 4;
    }

    static String formatTelegramMessage(
            String locationLabel,
            String happening,
            String impact,
            String solution,
            boolean en,
            boolean aiAnalyzed
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append("📍 ").append(locationLabel);
        if (aiAnalyzed) {
            sb.append(en ? "  ✨ AI Analyzed" : "  ✨ វិភាគដោយ AI");
        }
        sb.append("\n");
        sb.append(en ? "⚠️ What's happening: " : "⚠️ ស្ថានភាព៖ ").append(happening);
        if (impact != null && !impact.isBlank()) {
            sb.append("\n").append(en ? "🩺 Potential impact: " : "🩺 ផលប៉ះពាល់៖ ").append(impact);
        }
        if (solution != null && !solution.isBlank()) {
            sb.append("\n").append(en ? "✅ What to do: " : "✅ វិធីការពារ និងដោះស្រាយ៖ ").append(solution);
        }
        return sb.toString();
    }

    static String buildHtmlEmail(
            String locationLabel,
            String severity,
            String happening,
            String impact,
            String solution,
            boolean en,
            boolean aiAnalyzed
    ) {
        String escLoc = HtmlUtils.htmlEscape(locationLabel == null ? "" : locationLabel);
        String escSev = HtmlUtils.htmlEscape(severity == null ? "INFO" : severity);
        String escHap = HtmlUtils.htmlEscape(happening == null ? "" : happening);
        String escImp = HtmlUtils.htmlEscape(impact == null ? "" : impact);
        String escSol = HtmlUtils.htmlEscape(solution == null ? "" : solution);

        String aiBadge = aiAnalyzed
                ? "<span style=\"display:inline-block;margin-left:8px;padding:4px 10px;border-radius:9999px;background:rgba(255,255,255,0.18);color:#e6f9fb;font-size:12px;font-weight:600;\">"
                + (en ? "✨ AI Analyzed" : "✨ វិភាគដោយ AI") + "</span>"
                : "";

        String impactBlock = escImp.isEmpty() ? "" : """
                <div style="margin-top:14px;padding:16px;border-radius:16px;background:#f4f7f8;border:1px solid #e1eaec;">
                  <div style="font-size:12px;font-weight:700;color:#46595f;margin-bottom:6px;">%s</div>
                  <div style="font-size:14.5px;line-height:1.65;color:#10222c;">%s</div>
                </div>
                """.formatted(en ? "🩺 Potential impact (People & Crops)" : "🩺 ផលប៉ះពាល់ចំពោះមនុស្ស និងដំណាំ", escImp);

        String solutionBlock = escSol.isEmpty() ? "" : """
                <div style="margin-top:14px;padding:16px;border-radius:16px;background:#e8f5ef;border:1px solid #c5e6d6;">
                  <div style="font-size:12px;font-weight:700;color:#1e6b42;margin-bottom:6px;">%s</div>
                  <div style="font-size:14.5px;line-height:1.65;color:#10222c;">%s</div>
                </div>
                """.formatted(en ? "✅ What to do" : "✅ វិធីការពារ និងដោះស្រាយ", escSol);

        return """
                <!DOCTYPE html>
                <html lang="%s">
                <body style="margin:0;padding:24px 12px;background:#eaf0ef;font-family:'Kantumruy Pro',-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;color:#10222c;">
                  <div style="max-width:580px;margin:0 auto;background:#ffffff;border-radius:24px;overflow:hidden;border:1px solid #dce6e8;box-shadow:0 12px 32px rgba(16,34,44,0.08);">
                    <div style="background:#0D565D;padding:22px 24px;color:#ffffff;">
                      <div style="font-size:12px;letter-spacing:0.02em;opacity:0.85;">%s</div>
                      <div style="margin-top:6px;font-size:20px;font-weight:700;line-height:1.35;">📍 %s %s</div>
                      <div style="margin-top:8px;">
                        <span style="display:inline-block;padding:4px 12px;border-radius:9999px;background:rgba(255,255,255,0.16);font-size:12px;font-weight:600;">%s</span>
                      </div>
                    </div>
                    <div style="padding:22px 24px 26px;">
                      <div style="padding:16px;border-radius:16px;background:#fcf5e6;border:1px solid #f0ddb3;">
                        <div style="font-size:12px;font-weight:700;color:#7a5400;margin-bottom:6px;">%s</div>
                        <div style="font-size:15px;line-height:1.65;color:#10222c;font-weight:500;">%s</div>
                      </div>
                      %s
                      %s
                      <div style="margin-top:22px;text-align:center;">
                        <a href="%s" style="display:inline-block;padding:12px 24px;border-radius:9999px;background:#0D565D;color:#ffffff;text-decoration:none;font-size:14px;font-weight:600;">%s →</a>
                      </div>
                    </div>
                  </div>
                </body>
                </html>
                """.formatted(
                en ? "en" : "km",
                en ? "Cambodia Weather & Agriculture Alert" : "ប្រព័ន្ធព្រមានអាកាសធាតុ និងកសិកម្មកម្ពុជា",
                escLoc,
                aiBadge,
                escSev,
                en ? "⚠️ What's happening" : "⚠️ ស្ថានភាពបច្ចុប្បន្ន",
                escHap,
                impactBlock,
                solutionBlock,
                ADVICE_URL,
                en ? "View full safety & crop advice" : "មើលការណែនាំសុវត្ថិភាព និងដំណាំលម្អិត"
        );
    }

    private static String firstNonBlank(String primary, String fallback) {
        return (primary != null && !primary.isBlank()) ? primary : (fallback == null ? "" : fallback);
    }

    private record Delivery(
            long subscription, String channel, String target, String language,
            String locationCode, String severity, String en, String kh,
            String happeningEn, String happeningKh, String impactEn, String impactKh,
            String solutionEn, String solutionKh, boolean aiAnalyzed, int attempt
    ) {}

    public NotificationLog sendDirect(String channel, String target, String subject, String message) {
        String normalized = channel.trim().toUpperCase();
        validateTarget(normalized, target.trim());
        String html = buildHtmlEmail("Cambodia", "INFO", message, null, null, true, false);
        return deliver(null, normalized, target.trim(), subject, message, html);
    }

    private NotificationLog deliver(Long subId, String channel, String target, String subject, String plainText, String htmlBody) {
        String status = "SKIPPED";
        String error = null;
        try {
            if ("TELEGRAM".equals(channel)) {
                boolean sent = telegramBotClient.sendMessage(target, plainText);
                status = sent ? "SENT" : "SKIPPED";
            } else if ("EMAIL".equals(channel)) {
                boolean sent = sendEmail(target, subject, plainText, htmlBody);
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
                .message(plainText)
                .status(status)
                .sentAt(OffsetDateTime.now())
                .errorMessage(error)
                .build());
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
