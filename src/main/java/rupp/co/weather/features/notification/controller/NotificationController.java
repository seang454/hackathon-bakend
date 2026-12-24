package rupp.co.weather.features.notification.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import rupp.co.weather.features.auth.service.JwtService;
import rupp.co.weather.features.notification.domain.NotificationLog;
import rupp.co.weather.features.notification.domain.NotificationSubscription;
import rupp.co.weather.features.notification.dto.SubscriptionRequestDto;
import rupp.co.weather.features.notification.service.NotificationService;

import java.util.List;

@RestController
@RequestMapping("/api/v1/notifications")
@RequiredArgsConstructor
@Tag(name = "Notifications", description = "Telegram Bot & Email alert subscriptions and delivery logs")
public class NotificationController {

    private final NotificationService notificationService;

    @PostMapping("/subscribe")
    @Operation(summary = "Subscribe a Telegram chat_id or Email to weather alerts for a location")
    public NotificationSubscription subscribe(
            @AuthenticationPrincipal JwtService.JwtPrincipal principal,
            @Valid @RequestBody SubscriptionRequestDto request
    ) {
        return notificationService.subscribe(principal.userId(), request);
    }

    @GetMapping("/subscriptions")
    @Operation(summary = "List active notification subscriptions for the current user (or all for admin)")
    public List<NotificationSubscription> subscriptions(
            @AuthenticationPrincipal JwtService.JwtPrincipal principal
    ) {
        boolean isAdmin = "ROLE_ADMIN".equals(principal.role());
        return notificationService.listActiveSubscriptions(principal.userId(), isAdmin);
    }

    @DeleteMapping("/subscriptions/{id}")
    @Operation(summary = "Disable/unsubscribe a notification subscription (owner or admin only)")
    public void unsubscribe(
            @AuthenticationPrincipal JwtService.JwtPrincipal principal,
            @PathVariable Long id
    ) {
        boolean isAdmin = "ROLE_ADMIN".equals(principal.role());
        notificationService.unsubscribe(principal.userId(), isAdmin, id);
    }

    @GetMapping("/logs")
    @Operation(summary = "View recent notification delivery logs for the current user (or all for admin)")
    public List<NotificationLog> logs(
            @AuthenticationPrincipal JwtService.JwtPrincipal principal
    ) {
        boolean isAdmin = "ROLE_ADMIN".equals(principal.role());
        return notificationService.getRecentLogs(principal.userId(), isAdmin);
    }

    @PostMapping("/test")
    @Operation(summary = "Send a test Telegram or Email notification")
    public NotificationLog sendTest(
            @RequestParam String channel,
            @RequestParam String target,
            @RequestParam(defaultValue = "Test alert from Cambodia Weather & Agriculture Platform") String message
    ) {
        return notificationService.sendDirect(channel, target, "Cambodia Weather Test", message);
    }
}
