package rupp.co.weather.features.auth.service;

import org.springframework.transaction.support.TransactionTemplate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import rupp.co.weather.common.cleaning.DataCleaner;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.auth.dto.AuthResponseDto;
import rupp.co.weather.features.notification.client.TelegramBotClient;
import rupp.co.weather.features.notification.config.TelegramProperties;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 1-Tap Telegram Bot Deep-Link Login (t.me/<bot>?start=login_<token>).
 * Uses PostgreSQL for multi-pod Kubernetes safety and Telegram Webhook for instant replies.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TelegramBotLoginService {

    private final JdbcTemplate jdbc;
    private final TelegramProperties telegramProperties;
    private final TelegramBotClient telegramBotClient;
    private final AuthService authService;

    private final TransactionTemplate transactions;

    @EventListener(ApplicationReadyEvent.class)
    public void registerWebhookOnStartup() {
        if (!telegramProperties.isEnabled()
                || telegramProperties.getBotToken() == null
                || telegramProperties.getBotToken().isBlank()) {
            return;
        }
        try {
            telegramBotClient.setWebhook(telegramProperties.getWebhookUrl(), computeWebhookSecret());
        } catch (Exception ex) {
            log.warn("Could not auto-register Telegram webhook on startup ({})", ex.getClass().getSimpleName());
        }
    }

    public Map<String, Object> startLogin(String locationCode, String preferredLang) {
        return startLogin(locationCode, preferredLang, null);
    }

    public Map<String, Object> startLogin(String locationCode, String preferredLang, Long linkUserId) {
        if (!telegramProperties.isEnabled() || telegramProperties.getBotToken() == null || telegramProperties.getBotToken().isBlank()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Telegram bot login is not configured on the server");
        }
        String token = UUID.randomUUID().toString().replace("-", "");
        String cleanLoc = DataCleaner.normalizeAdminCode(locationCode);
        String lang = (preferredLang != null && preferredLang.trim().equalsIgnoreCase("en")) ? "en" : "km";
        Instant expiresAt = Instant.now().plusSeconds(600);

        jdbc.update(
                "INSERT INTO telegram_login_sessions (token, location_code, preferred_lang, link_user_id, status, expires_at) VALUES (?, ?, ?, ?, 'PENDING', ?)",
                token, cleanLoc, lang, linkUserId, Timestamp.from(expiresAt)
        );
        // Clean up old expired sessions opportunistically
        jdbc.update("DELETE FROM telegram_login_sessions WHERE expires_at < NOW() - INTERVAL '1 hour'");

        String botUsername = (telegramProperties.getBotUsername() == null || telegramProperties.getBotUsername().isBlank())
                ? "CambodiaWeatherAlertBot"
                : telegramProperties.getBotUsername().replaceFirst("^@", "");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("token", token);
        result.put("botUsername", botUsername);
        result.put("deepLink", "https://t.me/" + botUsername + "?start=login_" + token);
        result.put("expiresInSeconds", 600);
        return result;
    }

    public Map<String, Object> checkStatus(String token) {
        if (token == null || !token.matches("^[a-f0-9]{16,64}$")) {
            return Map.of("status", "EXPIRED");
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT status, user_id, link_user_id, full_name, role, preferred_lang, telegram_chat_id, jwt_token, error_message, expires_at FROM telegram_login_sessions WHERE token = ?",
                token
        );
        if (rows.isEmpty()) {
            return Map.of("status", "EXPIRED");
        }
        Map<String, Object> row = rows.getFirst();
        String status = String.valueOf(row.get("status"));
        Timestamp expiresAt = (Timestamp) row.get("expires_at");
        if (expiresAt != null && expiresAt.toInstant().isBefore(Instant.now())) {
            return Map.of("status", "EXPIRED");
        }
        if ("FAILED".equals(status)) {
            jdbc.update("UPDATE telegram_login_sessions SET status = 'CONSUMED' WHERE token = ? AND status = 'FAILED'", token);
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("status", "FAILED");
            err.put("message", row.get("error_message") != null ? row.get("error_message") : "Could not link Telegram account.");
            return err;
        }
        if ("APPROVED".equals(status)) {
            boolean isLink = row.get("link_user_id") != null;
            // Concurrent polls may have read the same row. Only the winning update releases the result.
            int claimed = jdbc.update("""
                    UPDATE telegram_login_sessions SET status = 'CONSUMED', jwt_token = NULL
                    WHERE token = ? AND status = 'APPROVED' AND expires_at > clock_timestamp()
                      AND (link_user_id IS NOT NULL OR jwt_token IS NOT NULL)
                    """, token);
            if (claimed != 1) return Map.of("status", "EXPIRED");
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("status", isLink ? "LINKED" : "APPROVED");
            if (!isLink) {
                resp.put("token", row.get("jwt_token"));
            }
            resp.put("userId", row.get("user_id"));
            resp.put("fullName", row.get("full_name"));
            resp.put("role", row.get("role"));
            resp.put("preferredLang", row.get("preferred_lang"));
            resp.put("telegramChatId", row.get("telegram_chat_id"));
            return resp;
        }
        if ("CONSUMED".equals(status)) {
            return Map.of("status", "EXPIRED");
        }
        return Map.of("status", "PENDING");
    }

    public void handleWebhookUpdate(String secretHeader, JsonNode update) {
        String expected = computeWebhookSecret();
        if (!telegramProperties.isEnabled() || expected == null || secretHeader == null || !MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                secretHeader.getBytes(StandardCharsets.UTF_8))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Invalid Telegram webhook secret");
        }
        if (update == null || !update.has("message")) {
            return;
        }
        JsonNode message = update.path("message");
        String text = message.path("text").asString("").trim();
        long chatIdNum = message.path("chat").path("id").asLong(0L);
        if (chatIdNum == 0L || text.isEmpty()) {
            return;
        }
        String chatId = String.valueOf(chatIdNum);
        JsonNode from = message.path("from");
        String firstName = from.path("first_name").asString("");
        String lastName = from.path("last_name").asString("");
        String username = from.path("username").asString("");
        String displayName = (firstName + " " + lastName).trim();
        if (displayName.isBlank()) {
            displayName = !username.isBlank() ? "@" + username : "Telegram User " + chatId;
        }

        if (text.startsWith("/start login_")) {
            String loginToken = text.substring("/start login_".length()).trim().split("\\s+")[0];
            if (!"private".equals(message.path("chat").path("type").asString(""))
                    || from.path("id").asLong(0L) != chatIdNum) return;
            approveLoginToken(loginToken, chatId, displayName);
            return;
        }

        if (text.startsWith("/start")) {
            try {
                telegramBotClient.sendMessage(
                        chatId,
                        "សួស្ដី " + displayName + "! សូមស្វាគមន៍មកកាន់ Cambodia Weather Alert 🌦️\n"
                                + "ចូលទៅកាន់ https://weather-forecast.seang.shop/sign-in ហើយចុច 'Continue with Telegram' ដើម្បីភ្ជាប់គណនី និងទទួលការព្រមានអាកាសធាតុស្វ័យប្រវត្តិ។\n\n"
                                + "Welcome to Cambodia Weather Alert! Visit https://weather-forecast.seang.shop/sign-in and tap 'Continue with Telegram' to connect your account."
                );
            } catch (Exception ex) {
                log.warn("Failed to send /start greeting ({})", ex.getClass().getSimpleName());
            }
        }
    }

    private void approveLoginToken(String loginToken, String chatId, String displayName) {
        if (!loginToken.matches("^[a-f0-9]{16,64}$")) {
            return;
        }
        // Serialize approval across pods, and release the connection before contacting Telegram.
        final String[] linkError = new String[1];
        final boolean[] wasLink = new boolean[1];
        AuthResponseDto auth = transactions.execute(tx -> {
            var rows = jdbc.queryForList("""
                    SELECT location_code, preferred_lang, link_user_id FROM telegram_login_sessions
                    WHERE token = ? AND status = 'PENDING' AND expires_at > clock_timestamp()
                    FOR UPDATE
                    """, loginToken);
            if (rows.isEmpty()) return null;
            var row = rows.getFirst();
            String loc = (String) row.get("location_code");
            String language = (String) row.get("preferred_lang");
            Number linkNum = (Number) row.get("link_user_id");
            if (linkNum != null) {
                wasLink[0] = true;
                try {
                    var linked = authService.linkTelegramChatId(linkNum.longValue(), chatId, loc, language);
                    int approved = jdbc.update("""
                            UPDATE telegram_login_sessions SET status = 'APPROVED', user_id = ?, full_name = ?,
                                role = ?, telegram_chat_id = ?, jwt_token = NULL
                            WHERE token = ? AND status = 'PENDING' AND expires_at > clock_timestamp()
                            """, linked.userId(), linked.fullName(), linked.role(), chatId, loginToken);
                    if (approved != 1) {
                        tx.setRollbackOnly();
                        return null;
                    }
                    return linked;
                } catch (ApiException ex) {
                    linkError[0] = ex.getMessage();
                    jdbc.update("""
                            UPDATE telegram_login_sessions SET status = 'FAILED', error_message = ?
                            WHERE token = ? AND status = 'PENDING'
                            """, ex.getMessage(), loginToken);
                    return null;
                }
            }
            var account = authService.completeTelegramBotLogin(chatId, displayName, loc, language);
            int approved = jdbc.update("""
                    UPDATE telegram_login_sessions SET status = 'APPROVED', user_id = ?, full_name = ?,
                        role = ?, telegram_chat_id = ?, jwt_token = ?
                    WHERE token = ? AND status = 'PENDING' AND expires_at > clock_timestamp()
                    """, account.userId(), account.fullName(), account.role(), chatId, account.token(), loginToken);
            if (approved != 1) {
                tx.setRollbackOnly();
                return null;
            }
            return account;
        });
        if (linkError[0] != null) {
            safeReply(chatId, "⚠️ មិនអាចភ្ជាប់ Telegram បានទេ៖ " + linkError[0] + "\nCould not link Telegram: " + linkError[0]);
            return;
        }
        if (auth == null) {
            safeReply(chatId, "តំណនេះបានផុតកំណត់ ឬបានប្រើរួច។\nThis login link was already used or expired.");
            return;
        }
        String lang = auth.preferredLang();
        String msg;
        if (wasLink[0]) {
            msg = "en".equals(lang)
                    ? "✅ Telegram linked to your Cambodia Weather account (" + auth.fullName() + ")!\nAutomatic Telegram weather alerts are now active alongside your existing settings."
                    : "✅ បានភ្ជាប់ Telegram ទៅគណនី Cambodia Weather របស់អ្នក (" + auth.fullName() + ") ដោយជោគជ័យ!\nការព្រមានអាកាសធាតុតាម Telegram ត្រូវបានបើករួចរាល់។";
        } else {
            msg = "en".equals(lang)
                    ? "✅ Signed in to Cambodia Weather as " + auth.fullName() + "!\nAutomatic Telegram weather alerts are now active for your account. You can return to your browser."
                    : "✅ បានចូលគណនី Cambodia Weather ដោយជោគជ័យ (" + auth.fullName() + ")!\nការព្រមានអាកាសធាតុស្វ័យប្រវត្តិតាម Telegram ត្រូវបានបើករួចរាល់។ សូមត្រឡប់ទៅគេហទំព័រវិញ។";
        }
        safeReply(chatId, msg);
    }

    private void safeReply(String chatId, String text) {
        try {
            telegramBotClient.sendMessage(chatId, text);
        } catch (Exception ex) {
            log.warn("Failed to send Telegram login confirmation ({})", ex.getClass().getSimpleName());
        }
    }

    private String computeWebhookSecret() {
        String token = telegramProperties.getBotToken();
        if (token == null || token.isBlank()) return null;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(("webhook:" + token.trim()).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 32);
        } catch (Exception ex) {
            return null;
        }
    }
}
