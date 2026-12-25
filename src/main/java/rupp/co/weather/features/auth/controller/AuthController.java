package rupp.co.weather.features.auth.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import rupp.co.weather.features.auth.domain.FavoriteLocation;
import rupp.co.weather.features.auth.dto.AuthResponseDto;
import rupp.co.weather.features.auth.dto.FavoriteLocationRequestDto;
import rupp.co.weather.features.auth.dto.GoogleLoginRequestDto;
import rupp.co.weather.features.auth.dto.LoginRequestDto;
import rupp.co.weather.features.auth.dto.RegisterRequestDto;
import rupp.co.weather.features.auth.dto.TelegramLoginRequestDto;
import rupp.co.weather.features.auth.service.AccountService;
import rupp.co.weather.features.auth.service.AuthService;
import rupp.co.weather.features.auth.service.JwtService;
import rupp.co.weather.features.auth.service.TelegramBotLoginService;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
@Tag(name = "Auth", description = "User registration/login (email or phone + JWT) and saved favorite locations/farm plots")
public class AuthController {

    private final AuthService authService;
    private final AccountService accountService;
    private final TelegramBotLoginService telegramBotLoginService;

    @PostMapping("/register")
    @Operation(summary = "Register a user by email or phone (first registered user gets ROLE_ADMIN)")
    public AuthResponseDto register(@Valid @RequestBody RegisterRequestDto request) {
        return authService.register(request);
    }

    @PostMapping("/login")
    @Operation(summary = "Login with email or phone + password to receive a JWT Bearer token")
    public AuthResponseDto login(@Valid @RequestBody LoginRequestDto request) {
        return authService.login(request);
    }

    @PostMapping("/telegram")
    @Operation(summary = "Login or register via Telegram Login Widget (verifies HMAC-SHA256 signature & auto-subscribes alerts)")
    public AuthResponseDto telegramLogin(@Valid @RequestBody TelegramLoginRequestDto request) {
        return authService.telegramLogin(request);
    }

    @PostMapping("/telegram/start")
    @Operation(summary = "Start 1-Tap Telegram Bot deep-link login (or link Telegram to the current signed-in account)")
    public Map<String, Object> startTelegramBotLogin(
            @AuthenticationPrincipal JwtService.JwtPrincipal principal,
            @RequestBody(required = false) Map<String, String> body
    ) {
        String locationCode = body != null ? body.get("locationCode") : null;
        String preferredLang = body != null ? body.get("preferredLang") : "km";
        Long linkUserId = principal != null ? principal.userId() : null;
        return telegramBotLoginService.startLogin(locationCode, preferredLang, linkUserId);
    }

    @GetMapping("/telegram/status/{token}")
    @Operation(summary = "Poll 1-Tap Telegram Bot login approval status")
    public Map<String, Object> telegramBotLoginStatus(@PathVariable String token) {
        return telegramBotLoginService.checkStatus(token);
    }

    @PostMapping("/telegram/webhook")
    @Operation(summary = "Telegram Bot webhook receiver for /start login_<token> approvals")
    public Map<String, Object> telegramWebhook(
            @RequestHeader(value = "X-Telegram-Bot-Api-Secret-Token", required = false) String secretHeader,
            @RequestBody JsonNode update
    ) {
        telegramBotLoginService.handleWebhookUpdate(secretHeader, update);
        return Map.of("ok", true);
    }

    @PostMapping("/google")
    @Operation(summary = "Login or register via Google Sign-In ID token & auto-subscribe Email alerts")
    public AuthResponseDto googleLogin(@Valid @RequestBody GoogleLoginRequestDto request) {
        return authService.googleLogin(request);
    }

    @PostMapping("/google/link")
    @Operation(summary = "Link a verified Gmail via Google Sign-In to the current authenticated account & enable Email alerts")
    public AuthResponseDto linkGoogleEmail(
            @AuthenticationPrincipal JwtService.JwtPrincipal principal,
            @Valid @RequestBody GoogleLoginRequestDto request
    ) {
        return authService.linkGoogleEmail(principal.userId(), request);
    }

    public record EmailRequest(@NotBlank @Size(max = 150) String email) {}

    public record CodeRequest(@NotBlank @Size(max = 20) String code) {}

    public record ResetRequest(@NotBlank @Size(max = 150) String email, @NotBlank @Size(max = 20) String code,
                               @NotBlank @Size(min = 10, max = 72) String password) {}

    public record DeleteRequest(@NotBlank @Pattern(regexp = "DELETE") String confirm) {}

    @PostMapping("/password/forgot")
    @Operation(summary = "Email a password reset code. The answer is the same whether or not the account exists")
    public Map<String, Object> forgotPassword(@Valid @RequestBody EmailRequest request) {
        accountService.forgotPassword(request.email());
        return Map.of("ok", true);
    }

    @PostMapping("/password/reset")
    @Operation(summary = "Choose a new password with an emailed code. Signs out every device")
    public Map<String, Object> resetPassword(@Valid @RequestBody ResetRequest request) {
        accountService.resetPassword(request.email(), request.code(), request.password());
        return Map.of("ok", true);
    }

    @PostMapping("/email/code")
    @Operation(summary = "Email a code that confirms the current account's email address")
    public Map<String, Object> sendEmailCode(@AuthenticationPrincipal JwtService.JwtPrincipal principal) {
        accountService.sendEmailCode(principal.userId());
        return Map.of("ok", true);
    }

    @PostMapping("/email/verify")
    @Operation(summary = "Confirm the current account's email address with the emailed code")
    public Map<String, Object> verifyEmail(@AuthenticationPrincipal JwtService.JwtPrincipal principal,
                                           @Valid @RequestBody CodeRequest request) {
        accountService.verifyEmail(principal.userId(), request.code());
        return Map.of("ok", true);
    }

    @PostMapping("/account/sign-out-everywhere")
    @Operation(summary = "Sign out every device, including this one")
    public Map<String, Object> signOutEverywhere(@AuthenticationPrincipal JwtService.JwtPrincipal principal) {
        accountService.signOutEverywhere(principal.userId());
        return Map.of("ok", true);
    }

    @GetMapping("/account/export")
    @Operation(summary = "Download everything stored about the current account")
    public Map<String, Object> exportAccount(@AuthenticationPrincipal JwtService.JwtPrincipal principal) {
        return accountService.export(principal.userId());
    }

    @PostMapping("/account/delete")
    @Operation(summary = "Delete the current account's personal data")
    public Map<String, Object> deleteAccount(@AuthenticationPrincipal JwtService.JwtPrincipal principal,
                                             @Valid @RequestBody DeleteRequest request) {
        accountService.delete(principal.userId());
        return Map.of("ok", true);
    }

    @GetMapping("/me")
    @Operation(summary = "Get current authenticated user profile")
    public AuthResponseDto me(@AuthenticationPrincipal JwtService.JwtPrincipal principal) {
        return authService.getProfile(principal.userId());
    }

    @GetMapping("/favorites")
    @Operation(summary = "List current user's saved locations & farm plots")
    public List<FavoriteLocation> favorites(@AuthenticationPrincipal JwtService.JwtPrincipal principal) {
        return authService.getFavorites(principal.userId());
    }

    @PostMapping("/favorites")
    @Operation(summary = "Save a favorite location or farm plot")
    public FavoriteLocation addFavorite(
            @AuthenticationPrincipal JwtService.JwtPrincipal principal,
            @Valid @RequestBody FavoriteLocationRequestDto request
    ) {
        return authService.addFavorite(principal.userId(), request);
    }

    @DeleteMapping("/favorites/{id}")
    @Operation(summary = "Delete a saved location or farm plot")
    public void deleteFavorite(
            @AuthenticationPrincipal JwtService.JwtPrincipal principal,
            @PathVariable Long id
    ) {
        authService.deleteFavorite(principal.userId(), id);
    }
}
