package rupp.co.weather.features.auth.service;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import rupp.co.weather.common.cleaning.DataCleaner;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.auth.domain.FavoriteLocation;
import rupp.co.weather.features.auth.domain.User;
import rupp.co.weather.features.auth.dto.AuthResponseDto;
import rupp.co.weather.features.auth.dto.FavoriteLocationRequestDto;
import rupp.co.weather.features.auth.dto.LoginRequestDto;
import rupp.co.weather.features.auth.dto.RegisterRequestDto;
import rupp.co.weather.features.auth.repository.FavoriteLocationRepository;
import rupp.co.weather.features.auth.repository.UserRepository;
import rupp.co.weather.features.billing.domain.SubscriptionPlan;
import rupp.co.weather.features.billing.service.BillingService;

import java.time.OffsetDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepository;
    private final FavoriteLocationRepository favoriteRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final BillingService billingService;

    @Value("${app.security.auto-promote-first-admin:false}")
    private boolean autoPromoteFirstAdmin;

    @Transactional
    public AuthResponseDto register(RegisterRequestDto req) {
        String email = DataCleaner.cleanText(req.email());
        String phone = DataCleaner.cleanText(req.phone());
        if (email == null && phone == null) {
            throw ApiException.badRequest("Provide either email or phone number");
        }
        if (email != null && userRepository.findByEmailIgnoreCase(email).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "Email already registered");
        }
        if (phone != null && userRepository.findByPhone(phone).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "Phone number already registered");
        }

        String role = (autoPromoteFirstAdmin && userRepository.count() == 0) ? "ROLE_ADMIN" : "ROLE_USER";
        String lang = (req.preferredLang() == null || req.preferredLang().isBlank())
                ? "km" : req.preferredLang().trim().toLowerCase();

        User user;
        try {
            user = userRepository.save(User.builder()
                    .email(email)
                    .phone(phone)
                    .fullName(req.fullName().trim())
                    .passwordHash(passwordEncoder.encode(req.password()))
                    .role(role)
                    .preferredLang(lang)
                    .telegramChatId(DataCleaner.cleanText(req.telegramChatId()))
                    .createdAt(OffsetDateTime.now())
                    .build());
        } catch (DataIntegrityViolationException ex) {
            throw new ApiException(HttpStatus.CONFLICT, "Email or phone number already registered");
        }

        String subject = email != null ? email : phone;
        String token = jwtService.generateToken(user.getId(), subject, user.getRole());
        return toAuthResponse(user, token);
    }

    public AuthResponseDto login(LoginRequestDto req) {
        String id = req.identifier().trim();
        User user = userRepository.findByEmailIgnoreCase(id)
                .or(() -> userRepository.findByPhone(id))
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Invalid credentials"));

        if (!passwordEncoder.matches(req.password(), user.getPasswordHash())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Invalid credentials");
        }
        String subject = user.getEmail() != null ? user.getEmail() : user.getPhone();
        String token = jwtService.generateToken(user.getId(), subject, user.getRole());
        return toAuthResponse(user, token);
    }

    public AuthResponseDto getProfile(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.notFound("User not found"));
        return toAuthResponse(user, null);
    }

    public List<FavoriteLocation> getFavorites(Long userId) {
        return favoriteRepository.findByUserIdOrderByCreatedAtDesc(userId);
    }

    public FavoriteLocation addFavorite(Long userId, FavoriteLocationRequestDto req) {
        SubscriptionPlan plan = billingService.getEffectivePlan(userId);
        long currentCount = favoriteRepository.countByUserId(userId);
        if (currentCount >= plan.getMaxFavoriteLocations()) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    String.format("Saved location limit reached (%d/%d on %s plan). Upgrade via Bakong KHQR for more plots.",
                            currentCount, plan.getMaxFavoriteLocations(), plan.getCode())
            );
        }
        String code = DataCleaner.normalizeAdminCode(req.locationCode());
        if (code == null) {
            throw ApiException.badRequest("Invalid locationCode: " + req.locationCode());
        }
        return favoriteRepository.save(FavoriteLocation.builder()
                .userId(userId)
                .locationCode(code)
                .label(req.label().trim())
                .cropCode(DataCleaner.cleanText(req.cropCode()))
                .createdAt(OffsetDateTime.now())
                .build());
    }

    public void deleteFavorite(Long userId, Long favoriteId) {
        FavoriteLocation fav = favoriteRepository.findByIdAndUserId(favoriteId, userId)
                .orElseThrow(() -> ApiException.notFound("Favorite location not found: " + favoriteId));
        favoriteRepository.delete(fav);
    }

    private AuthResponseDto toAuthResponse(User u, String token) {
        return new AuthResponseDto(
                token,
                u.getId(),
                u.getFullName(),
                u.getEmail(),
                u.getPhone(),
                u.getRole(),
                u.getPreferredLang()
        );
    }
}
