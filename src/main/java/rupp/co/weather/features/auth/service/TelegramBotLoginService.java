package rupp.co.weather.features.auth.service;

import jakarta.annotation.PostConstruct;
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

    @PostConstruct
    public void ensureTable() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS telegram_login_sessions (
                    token VARCHAR(64) PRIMARY KEY,
                    location_code VARCHAR(16),
                    preferred_lang VARCHAR(8) NOT NULL DEFAULT 'km',
                    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
                    user_id BIGINT,
                    full_name VARCHAR(150),
                    role VARCHAR(30),
                    telegram_chat_id VARCHAR(64),
                    jwt_token TEXT,
                    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                    expires_at TIMESTAMPTZ NOT NULL
                )
                """);
    }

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
            log.warn("Could not auto-register Telegram webhook on startup: {}", ex.getMessage());
        }
    }

    public Map<String, Object> startLogin(String locationCode, String preferredLang) {
        if (telegramProperties.getBotToken() == null || telegramProperties.getBotToken().isBlank()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Telegram bot login is not configured on the server");
        }
        String token = UUID.randomUUID().toString().replace("-", "");
        String cleanLoc = DataCleaner.normalizeAdminCode(locationCode);
        String lang = (preferredLang != null && preferredLang.trim().equalsIgnoreCase("en")) ? "en" : "km";
        Instant expiresAt = Instant.now().plusSeconds(600);

        jdbc.update(
                "INSERT INTO telegram_login_sessions (token, location_code, preferred_lang, status, expires_at) VALUES (?, ?, ?, 'PENDING', ?)",
                token, cleanLoc, lang, Timestamp.from(expiresAt)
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
                "SELECT status, user_id, full_name, role, preferred_lang, telegram_chat_id, jwt_token, expires_at FROM telegram_login_sessions WHERE token = ?",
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
        if ("APPROVED".equals(status)) {
            jdbc.update("UPDATE telegram_login_sessions SET status = 'CONSUMED', jwt_token = NULL WHERE token = ?", token);
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("status", "APPROVED");
            resp.put("token", row.get("jwt_token"));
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
        if (expected != null && (secretHeader == null || !MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                secretHeader.getBytes(StandardCharsets.UTF_8)))) {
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
                log.warn("Failed to send /start greeting to {}: {}", chatId, ex.getMessage());
            }
        }
    }

    private void approveLoginToken(String loginToken, String chatId, String displayName) {
        if (!loginToken.matches("^[a-f0-9]{16,64}$")) {
            return;
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT location_code, preferred_lang, status, expires_at FROM telegram_login_sessions WHERE token = ?",
                loginToken
        );
        if (rows.isEmpty()) {
            safeReply(chatId, "តំណភ្ជាប់ចូលគណនីនេះផុតកំណត់ហើយ។ សូមសាកម្ដងទៀតនៅលើគេហទំព័រ។\nThis login link has expired. Please try again on the website.");
            return;
        }
        Map<String, Object> row = rows.getFirst();
        Timestamp expiresAt = (Timestamp) row.get("expires_at");
        if (!"PENDING".equals(row.get("status")) || (expiresAt != null && expiresAt.toInstant().isBefore(Instant.now()))) {
            safeReply(chatId, "តំណភ្ជាប់ចូលគណនីនេះត្រូវបានប្រើ ឬផុតកំណត់ហើយ។\nThis login link was already used or expired.");
            return;
        }

        String locationCode = row.get("location_code") != null ? String.valueOf(row.get("location_code")) : null;
        String lang = row.get("preferred_lang") != null ? String.valueOf(row.get("preferred_lang")) : "km";

        AuthResponseDto auth = authService.completeTelegramBotLogin(chatId, displayName, locationCode, lang);

        jdbc.update(
                "UPDATE telegram_login_sessions SET status = 'APPROVED', user_id = ?, full_name = ?, role = ?, telegram_chat_id = ?, jwt_token = ? WHERE token = ?",
                auth.userId(), auth.fullName(), auth.role(), chatId, auth.token(), loginToken
        );

        String msg = "en".equals(lang)
                ? "✅ Signed in to Cambodia Weather as " + auth.fullName() + "!\nAutomatic Telegram weather alerts are now active for your account. You can return to your browser."
                : "✅ បានចូលគណនី Cambodia Weather ដោយជោគជ័យ (" + auth.fullName() + ")!\nការព្រមានអាកាសធាតុស្វ័យប្រវត្តិតាម Telegram ត្រូវបានបើករួចរាល់។ សូមត្រឡប់ទៅគេហទំព័រវិញ។";
        safeReply(chatId, msg);
    }

    private void safeReply(String chatId, String text) {
        try {
            telegramBotClient.sendMessage(chatId, text);
        } catch (Exception ex) {
            log.warn("Failed to send Telegram login confirmation to {}: {}", chatId, ex.getMessage());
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
