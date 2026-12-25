package rupp.co.weather.features.auth.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.auth.domain.User;
import rupp.co.weather.features.auth.repository.UserRepository;

import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Email codes, password reset, sign-out from all devices, and a person's right to a copy or removal of their data. */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccountService {

    private static final String VERIFY = "VERIFY_EMAIL";
    private static final String RESET = "RESET_PASSWORD";
    private static final int MAX_ATTEMPTS = 5;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final AccountMailer mailer;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public void sendEmailCode(Long userId) {
        requireMail();
        User user = user(userId);
        if (user.getEmail() == null || user.getEmail().isBlank()) throw ApiException.badRequest("This account has no email address.");
        if (Boolean.TRUE.equals(user.getEmailVerified())) return;
        String code = newCode(userId, VERIFY);
        if (code == null) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,
                    "Please wait a little before asking for another code. · សូមរង់ចាំបន្តិច មុនស្នើសុំលេខកូដថ្មី។");
        }
        try {
            mailer.sendCode(user.getEmail(), code, false, "en".equals(user.getPreferredLang()));
        } catch (RuntimeException ex) {
            log.warn("Could not send an email code ({})", ex.getClass().getSimpleName());
            throw ApiException.serviceUnavailable("The email could not be sent. Please try again later.");
        }
    }

    public void verifyEmail(Long userId, String code) {
        useCode(userId, VERIFY, code);
        jdbc.update("UPDATE users SET email_verified = TRUE WHERE id = ?", userId);
    }

    /** Gives the same answer whether or not the account exists. */
    public void forgotPassword(String email) {
        requireMail();
        String address = email.trim();
        Thread.startVirtualThread(() -> {
            try {
                users.findByEmailIgnoreCase(address).ifPresent(user -> {
                    String code = newCode(user.getId(), RESET);
                    if (code != null) mailer.sendCode(user.getEmail(), code, true, "en".equals(user.getPreferredLang()));
                });
            } catch (RuntimeException ex) {
                log.warn("Could not send a password reset code ({})", ex.getClass().getSimpleName());
            }
        });
    }

    public void resetPassword(String email, String code, String newPassword) {
        PasswordRules.check(newPassword, email.trim());
        User found = users.findByEmailIgnoreCase(email.trim()).orElseThrow(AccountService::wrongCode);
        useCode(found.getId(), RESET, code);
        transactions.executeWithoutResult(tx -> {
            User user = user(found.getId());
            proveEmailOwner(user);
            user.setPasswordHash(passwordEncoder.encode(newPassword));
            user.setTokenVersion(user.getTokenVersion() + 1);
            users.save(user);
        });
    }

    /**
     * Called when someone proves that they own the email address. If the address was never confirmed, somebody else
     * may have created the account, so every way that person had to get in is removed.
     */
    void proveEmailOwner(User user) {
        if (Boolean.TRUE.equals(user.getEmailVerified())) return;
        user.setPasswordHash(passwordEncoder.encode("closed-" + UUID.randomUUID()));
        user.setTokenVersion(user.getTokenVersion() + 1);
        if (Boolean.FALSE.equals(user.getEmailVerified()) && user.getTelegramChatId() != null) {
            user.setTelegramChatId(null);
            jdbc.update("UPDATE notification_subscriptions SET active = FALSE WHERE user_id = ? AND channel = 'TELEGRAM'", user.getId());
        }
        jdbc.update("UPDATE api_keys SET revoked_at = now() WHERE user_id = ? AND revoked_at IS NULL", user.getId());
        user.setEmailVerified(true);
    }

    public void signOutEverywhere(Long userId) {
        jdbc.update("UPDATE users SET token_version = token_version + 1 WHERE id = ?", userId);
    }

    public Map<String, Object> export(Long userId) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("exportedAt", OffsetDateTime.now());
        data.put("account", rows("SELECT id, email, email_verified, phone, full_name, preferred_lang, telegram_chat_id, created_at FROM users WHERE id = ?", userId));
        data.put("savedPlaces", rows("SELECT location_code, label, crop_code, created_at FROM favorite_locations WHERE user_id = ? ORDER BY created_at", userId));
        data.put("aiQuestions", rows("SELECT question, answer, location_code, crop_code, created_at FROM ai_conversations WHERE user_id = ? ORDER BY created_at", userId));
        data.put("alertSubscriptions", rows("SELECT channel, target, location_code, language, active, created_at FROM notification_subscriptions WHERE user_id = ? ORDER BY created_at", userId));
        data.put("alertRules", rows("SELECT location_code, metric, threshold, severity, active, created_at FROM alert_rules WHERE user_id = ? ORDER BY created_at", userId));
        data.put("messagesSent", rows("SELECT channel, target, message, status, sent_at FROM notification_logs WHERE user_id = ? ORDER BY sent_at", userId));
        data.put("payments", rows("SELECT plan_code, amount, currency, status, created_at, paid_at FROM payment_transactions WHERE user_id = ? ORDER BY created_at", userId));
        data.put("plans", rows("SELECT plan_code, status, starts_at, expires_at FROM user_subscriptions WHERE user_id = ? ORDER BY starts_at", userId));
        data.put("apiKeys", rows("SELECT name, key_prefix, created_at, last_used_at, revoked_at FROM api_keys WHERE user_id = ? ORDER BY id", userId));
        data.put("apiUsage", rows("SELECT day, requests FROM api_usage WHERE user_id = ? ORDER BY day", userId));
        return data;
    }

    /** Removes everything personal. Payment records stay for the accounts, but no longer point to a named person. */
    public void delete(Long userId) {
        if ("ROLE_ADMIN".equals(user(userId).getRole())) {
            throw new ApiException(HttpStatus.CONFLICT, "An administrator account cannot be deleted here.");
        }
        transactions.executeWithoutResult(tx -> {
            jdbc.update("DELETE FROM ai_conversations WHERE user_id = ?", userId);
            jdbc.update("DELETE FROM favorite_locations WHERE user_id = ?", userId);
            jdbc.update("DELETE FROM account_codes WHERE user_id = ?", userId);
            jdbc.update("DELETE FROM api_keys WHERE user_id = ?", userId);
            jdbc.update("DELETE FROM api_usage WHERE user_id = ?", userId);
            jdbc.update("DELETE FROM telegram_login_sessions WHERE user_id = ? OR link_user_id = ?", userId, userId);
            jdbc.update("DELETE FROM alert_deliveries WHERE subscription_id IN (SELECT id FROM notification_subscriptions WHERE user_id = ?)", userId);
            jdbc.update("UPDATE notification_subscriptions SET active = FALSE, target = 'deleted' WHERE user_id = ?", userId);
            jdbc.update("UPDATE notification_logs SET target = 'deleted', message = 'deleted' WHERE user_id = ?", userId);
            jdbc.update("UPDATE alert_rules SET active = FALSE WHERE user_id = ?", userId);
            jdbc.update("""
                    UPDATE users SET email = NULL, email_verified = NULL, phone = NULL, telegram_chat_id = NULL,
                        full_name = 'Deleted account', password_hash = ?, token_version = token_version + 1 WHERE id = ?
                    """, passwordEncoder.encode("deleted-" + UUID.randomUUID()), userId);
        });
    }

    private List<Map<String, Object>> rows(String sql, Long userId) {
        return jdbc.queryForList(sql, userId);
    }

    /** Null when a code was sent less than a minute ago, or ten times today. */
    private String newCode(Long userId, String purpose) {
        String code = "%08d".formatted(RANDOM.nextInt(100_000_000));
        int stored = jdbc.update("""
                INSERT INTO account_codes AS c (user_id, purpose, code_hash, expires_at)
                VALUES (?, ?, ?, now() + interval '15 minutes')
                ON CONFLICT (user_id, purpose) DO UPDATE SET
                    code_hash = EXCLUDED.code_hash, expires_at = EXCLUDED.expires_at, attempts = 0, sent_at = now(),
                    sends = CASE WHEN c.window_start < now() - interval '1 day' THEN 1 ELSE c.sends + 1 END,
                    window_start = CASE WHEN c.window_start < now() - interval '1 day' THEN now() ELSE c.window_start END
                WHERE c.sent_at < now() - interval '1 minute'
                  AND (c.sends < 10 OR c.window_start < now() - interval '1 day')
                """, userId, purpose, passwordEncoder.encode(code));
        return stored == 1 ? code : null;
    }

    /** Counts the attempt before comparing, so many guesses at the same time cannot get past the limit. */
    private void useCode(Long userId, String purpose, String code) {
        var hashes = jdbc.queryForList("""
                UPDATE account_codes SET attempts = attempts + 1
                WHERE user_id = ? AND purpose = ? AND expires_at > now() AND attempts < ? RETURNING code_hash
                """, String.class, userId, purpose, MAX_ATTEMPTS);
        String clean = code == null ? "" : code.replaceAll("\\s", "");
        if (hashes.isEmpty() || !passwordEncoder.matches(clean, hashes.getFirst())) throw wrongCode();
        // Expired rather than deleted, so the daily sending limit still counts. Only one caller can win.
        if (jdbc.update("UPDATE account_codes SET expires_at = now() WHERE user_id = ? AND purpose = ? AND code_hash = ? AND expires_at > now()",
                userId, purpose, hashes.getFirst()) != 1) throw wrongCode();
    }

    private static ApiException wrongCode() {
        return ApiException.badRequest("The code is wrong or too old. Please ask for a new one. · លេខកូដមិនត្រឹមត្រូវ ឬផុតកំណត់។ សូមស្នើសុំលេខកូដថ្មី។");
    }

    private void requireMail() {
        if (!mailer.isAvailable()) throw ApiException.serviceUnavailable("Email is not available right now. Please try again later.");
    }

    private User user(Long id) {
        return users.findById(id).orElseThrow(() -> ApiException.notFound("User not found"));
    }
}
