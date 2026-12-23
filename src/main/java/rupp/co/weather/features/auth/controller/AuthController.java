package rupp.co.weather.features.auth.controller;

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
import org.springframework.web.bind.annotation.RestController;
import rupp.co.weather.features.auth.domain.FavoriteLocation;
import rupp.co.weather.features.auth.dto.AuthResponseDto;
import rupp.co.weather.features.auth.dto.FavoriteLocationRequestDto;
import rupp.co.weather.features.auth.dto.LoginRequestDto;
import rupp.co.weather.features.auth.dto.RegisterRequestDto;
import rupp.co.weather.features.auth.dto.TelegramLoginRequestDto;
import rupp.co.weather.features.auth.service.AuthService;
import rupp.co.weather.features.auth.service.JwtService;

import java.util.List;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
@Tag(name = "Auth", description = "User registration/login (email or phone + JWT) and saved favorite locations/farm plots")
public class AuthController {

    private final AuthService authService;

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
