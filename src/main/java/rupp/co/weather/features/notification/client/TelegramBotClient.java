package rupp.co.weather.features.notification.client;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import rupp.co.weather.features.notification.config.TelegramProperties;

import java.util.Map;

/**
 * Sends alert messages via Telegram Bot API (POST /bot{token}/sendMessage).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TelegramBotClient {

    private final RestClient externalRestClient;
    private final TelegramProperties properties;

    /** Two buttons under the message. Telegram sends the pressed one back to the webhook as a callback_query. */
    public boolean askYesNo(String chatId, String text, String yes, String yesData, String no, String noData) {
        return send(Map.of("chat_id", chatId, "text", text, "reply_markup", Map.of("inline_keyboard", java.util.List.of(
                java.util.List.of(Map.of("text", yes, "callback_data", yesData)),
                java.util.List.of(Map.of("text", no, "callback_data", noData))))));
    }

    public boolean sendMessage(String chatId, String text) {
        return send(Map.of("chat_id", chatId, "text", text));
    }

    private boolean send(Map<String, Object> message) {
        if (!properties.isEnabled() || properties.getBotToken() == null || properties.getBotToken().isBlank()) {
            log.info("Telegram disabled or bot token empty — skipping send");
            return false;
        }
        String url = properties.getBaseUrl() + "/bot" + properties.getBotToken() + "/sendMessage";
        var response = externalRestClient
                .post()
                .uri(url)
                .contentType(MediaType.APPLICATION_JSON)
                .body(message)
                .retrieve()
                .body(tools.jackson.databind.JsonNode.class);
        if (response == null || !response.path("ok").isBoolean() || !response.path("ok").asBoolean()) {
            throw new IllegalStateException("Telegram did not confirm delivery");
        }
        return true;
    }

    public boolean setWebhook(String webhookUrl, String secretToken) {
        if (!properties.isEnabled() || properties.getBotToken() == null || properties.getBotToken().isBlank()) {
            return false;
        }
        if (webhookUrl == null || webhookUrl.isBlank()) {
            return false;
        }
        String url = properties.getBaseUrl() + "/bot" + properties.getBotToken() + "/setWebhook";
        var response = externalRestClient
                .post()
                .uri(url)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "url", webhookUrl,
                        "secret_token", secretToken,
                        "allowed_updates", java.util.List.of("message", "callback_query")
                ))
                .retrieve()
                .body(tools.jackson.databind.JsonNode.class);
        boolean ok = response != null && response.path("ok").asBoolean(false);
        log.info("Telegram setWebhook({}) -> ok={}", webhookUrl, ok);
        return ok;
    }
}
