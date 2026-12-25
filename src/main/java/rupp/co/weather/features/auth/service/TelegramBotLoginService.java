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

    private static final String EXPIRED_LINK = "តំណនេះបានផុតកំណត់ ឬបានប្រើរួច។\nThis login link was already used or expired.";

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
        String matchCode = "%04d".formatted(new java.security.SecureRandom().nextInt(10_000));

        jdbc.update(
                "INSERT INTO telegram_login_sessions (token, location_code, preferred_lang, link_user_id, match_code, status, expires_at) VALUES (?, ?, ?, ?, ?, 'PENDING', ?)",
                token, cleanLoc, lang, linkUserId, matchCode, Timestamp.from(expiresAt)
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
        result.put("matchCode", matchCode);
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
        if (update != null && update.has("callback_query")) {
            handleButton(update.path("callback_query"));
            return;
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
        String displayName = displayName(from, chatId);

        if (text.startsWith("/start login_")) {
            String loginToken = text.substring("/start login_".length()).trim().split("\\s+")[0];
            if (!"private".equals(message.path("chat").path("type").asString(""))
                    || from.path("id").asLong(0L) != chatIdNum) return;
            askToConfirm(loginToken, chatId);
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

    private static String displayName(JsonNode from, String chatId) {
        String name = (from.path("first_name").asString("") + " " + from.path("last_name").asString("")).trim();
        if (!name.isBlank()) return name;
        String username = from.path("username").asString("");
        return !username.isBlank() ? "@" + username : "Telegram User " + chatId;
    }

    /** Opening the link is not enough: somebody else may have sent it. The person must compare the code and press Yes. */
    private void askToConfirm(String loginToken, String chatId) {
        if (!loginToken.matches("^[a-f0-9]{32}$")) return;
        var rows = jdbc.queryForList("""
                UPDATE telegram_login_sessions SET telegram_chat_id = ?
                WHERE token = ? AND status = 'PENDING' AND expires_at > clock_timestamp()
                  AND (telegram_chat_id IS NULL OR telegram_chat_id = ?)
                RETURNING preferred_lang, match_code, link_user_id
                """, chatId, loginToken, chatId);
        if (rows.isEmpty()) {
            safeReply(chatId, EXPIRED_LINK);
            return;
        }
        var row = rows.getFirst();
        boolean en = "en".equals(row.get("preferred_lang"));
        boolean link = row.get("link_user_id") != null;
        String code = String.valueOf(row.get("match_code"));
        String text = en
                ? (link ? "Connect this Telegram to a Cambodia Weather account?" : "Sign in to Cambodia Weather in a browser?")
                    + "\n\nCode: " + code + "\n\nPress Yes only if the website is showing you this same code. If someone sent you this link, press No."
                : (link ? "ភ្ជាប់ Telegram នេះទៅគណនី Cambodia Weather ឬ?" : "ចូលគណនី Cambodia Weather ក្នុងកម្មវិធីរុករក ឬ?")
                    + "\n\nលេខកូដ៖ " + code + "\n\nចុច «បាទ/ចាស» តែពេលគេហទំព័របង្ហាញលេខកូដដូចគ្នានេះប៉ុណ្ណោះ។ បើមាននរណាម្នាក់ផ្ញើតំណនេះមកអ្នក សូមចុច «ទេ»។";
        try {
            telegramBotClient.askYesNo(chatId, text, en ? "Yes, the code matches" : "បាទ/ចាស លេខកូដដូចគ្នា", "yes:" + loginToken,
                    en ? "No, stop" : "ទេ បញ្ឈប់", "no:" + loginToken);
        } catch (Exception ex) {
            log.warn("Failed to send Telegram login question ({})", ex.getClass().getSimpleName());
        }
    }

    private void handleButton(JsonNode button) {
        JsonNode chat = button.path("message").path("chat");
        long person = button.path("from").path("id").asLong(0L);
        if (person == 0L || chat.path("id").asLong(0L) != person || !"private".equals(chat.path("type").asString(""))) return;
        String chatId = String.valueOf(person);
        String data = button.path("data").asString("");
        if (data.matches("^yes:[a-f0-9]{32}$")) {
            approveLoginToken(data.substring(4), chatId, displayName(button.path("from"), chatId));
        } else if (data.matches("^no:[a-f0-9]{32}$")) {
            int stopped = jdbc.update("""
                    UPDATE telegram_login_sessions SET status = 'FAILED', error_message = ?
                    WHERE token = ? AND telegram_chat_id = ? AND status = 'PENDING'
                    """, "Stopped in Telegram. · បានបញ្ឈប់ក្នុង Telegram។", data.substring(3), chatId);
            safeReply(chatId, stopped == 1 ? "បានបញ្ឈប់។ គ្មាននរណាបានចូលគណនីទេ។\nStopped. Nobody was signed in." : EXPIRED_LINK);
        }
    }

    private void approveLoginToken(String loginToken, String chatId, String displayName) {
        if (!loginToken.matches("^[a-f0-9]{16,64}$")) {
            return;
        }
        // Serialize approval across pods, and release the connection before contacting Telegram.
        final String[] linkError = new String[1];
        final boolean[] wasLink = new boolean[1];
        final boolean[] alerts = new boolean[1];
        AuthResponseDto auth = transactions.execute(tx -> {
            var rows = jdbc.queryForList("""
                    SELECT location_code, preferred_lang, link_user_id FROM telegram_login_sessions
                    WHERE token = ? AND telegram_chat_id = ? AND status = 'PENDING' AND expires_at > clock_timestamp()
                    FOR UPDATE
                    """, loginToken, chatId);
            if (rows.isEmpty()) return null;
            var row = rows.getFirst();
            String loc = (String) row.get("location_code");
            String language = (String) row.get("preferred_lang");
            alerts[0] = loc != null;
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
            jdbc.update("""
                    UPDATE telegram_login_sessions SET status = 'FAILED', error_message = ?
                    WHERE token = ? AND status = 'PENDING'
                    """, linkError[0], loginToken);
            safeReply(chatId, "⚠️ មិនអាចភ្ជាប់ Telegram បានទេ៖ " + linkError[0] + "\nCould not link Telegram: " + linkError[0]);
            return;
        }
        if (auth == null) {
            safeReply(chatId, EXPIRED_LINK);
            return;
        }
        String lang = auth.preferredLang();
        String msg;
        if (wasLink[0]) {
            msg = "en".equals(lang)
                    ? "✅ Telegram is connected to your Cambodia Weather account (" + auth.fullName() + ")."
                    : "✅ បានភ្ជាប់ Telegram ទៅគណនី Cambodia Weather របស់អ្នកហើយ (" + auth.fullName() + ")។";
        } else {
            msg = "en".equals(lang)
                    ? "✅ Signed in to Cambodia Weather as " + auth.fullName() + ". You can return to your browser."
                    : "✅ បានចូលគណនី Cambodia Weather ហើយ (" + auth.fullName() + ")។ សូមត្រឡប់ទៅគេហទំព័រវិញ។";
        }
        if (alerts[0]) {
            msg += "en".equals(lang) ? "\nYour place is saved for Telegram weather alerts."
                    : "\nទីតាំងរបស់អ្នកត្រូវបានរក្សាទុកសម្រាប់ការជូនដំណឹងតាម Telegram។";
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
