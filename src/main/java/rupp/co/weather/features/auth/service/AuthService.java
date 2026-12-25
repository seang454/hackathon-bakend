package rupp.co.weather.features.auth.service;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;
import rupp.co.weather.common.cleaning.DataCleaner;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.auth.domain.FavoriteLocation;
import rupp.co.weather.features.auth.domain.User;
import rupp.co.weather.features.auth.dto.AuthResponseDto;
import rupp.co.weather.features.auth.dto.FavoriteLocationRequestDto;
import rupp.co.weather.features.auth.dto.GoogleLoginRequestDto;
import rupp.co.weather.features.auth.dto.LoginRequestDto;
import rupp.co.weather.features.auth.dto.RegisterRequestDto;
import rupp.co.weather.features.auth.dto.TelegramLoginRequestDto;
import rupp.co.weather.features.auth.repository.FavoriteLocationRepository;
import rupp.co.weather.features.auth.repository.UserRepository;
import rupp.co.weather.features.billing.domain.SubscriptionPlan;
import rupp.co.weather.features.billing.service.BillingService;
import rupp.co.weather.features.notification.client.TelegramBotClient;
import rupp.co.weather.features.notification.config.TelegramProperties;
import rupp.co.weather.features.notification.dto.SubscriptionRequestDto;
import rupp.co.weather.features.notification.service.NotificationService;
import tools.jackson.databind.JsonNode;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepository;
    private final FavoriteLocationRepository favoriteRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AccountService accountService;
    private final BillingService billingService;
    private final TelegramProperties telegramProperties;
    private final NotificationService notificationService;
    private final TelegramBotClient telegramBotClient;
    private final RestClient externalRestClient;
    private final JdbcTemplate jdbc;

    @Value("${app.security.auto-promote-first-admin:false}")
    private boolean autoPromoteFirstAdmin;

    @Value("${app.security.google-client-id:}")
    private String googleClientId;

    @Transactional
    public AuthResponseDto register(RegisterRequestDto req) {
        String email = DataCleaner.cleanText(req.email());
        String phone = DataCleaner.cleanText(req.phone());
        if (email == null && phone == null) {
            throw ApiException.badRequest("Please enter your email or phone number.");
        }
        PasswordRules.check(req.password(), email);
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
                    .emailVerified(email != null ? false : null)
                    .phone(phone)
                    .fullName(req.fullName().trim())
                    .passwordHash(passwordEncoder.encode(req.password()))
                    .role(role)
                    .preferredLang(lang)
                    // Telegram identity is assigned only after verified Telegram login.
                    .createdAt(OffsetDateTime.now())
                    .build());
        } catch (DataIntegrityViolationException ex) {
            throw new ApiException(HttpStatus.CONFLICT, "Email or phone number already registered");
        }

        String subject = email != null ? email : phone;
        String token = jwtService.generateToken(user.getId(), subject, user.getRole(), user.getTokenVersion());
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
        String token = jwtService.generateToken(user.getId(), subject, user.getRole(), user.getTokenVersion());
        return toAuthResponse(user, token);
    }

    @Transactional
    public AuthResponseDto telegramLogin(TelegramLoginRequestDto req) {
        String botToken = telegramProperties.getBotToken();
        if (botToken == null || botToken.isBlank()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Telegram login is not configured on the server");
        }
        verifyTelegramSignature(req, botToken.trim());

        String chatId = String.valueOf(req.id());
        String lang = (req.preferredLang() == null || req.preferredLang().isBlank())
                ? "km" : req.preferredLang().trim().toLowerCase();
        if (!lang.equals("km") && !lang.equals("en")) {
            lang = "km";
        }

        String displayName = buildTelegramName(req);
        boolean isNewUser = false;
        User user = userRepository.findByTelegramChatId(chatId).orElse(null);
        if (user == null) {
            isNewUser = true;
            String role = (autoPromoteFirstAdmin && userRepository.count() == 0) ? "ROLE_ADMIN" : "ROLE_USER";
            user = userRepository.save(User.builder()
                    .fullName(displayName)
                    .passwordHash(passwordEncoder.encode("tg-" + UUID.randomUUID()))
                    .role(role)
                    .preferredLang(lang)
                    .telegramChatId(chatId)
                    .createdAt(OffsetDateTime.now())
                    .build());
        } else if (user.getFullName() == null || user.getFullName().isBlank()) {
            user.setFullName(displayName);
            user = userRepository.save(user);
        }

        // Automatically subscribe to Telegram weather alerts if a location was sent and not already subscribed
        String loc = DataCleaner.normalizeAdminCode(req.locationCode());
        if (loc != null) {
            final Long uid = user.getId();
            boolean alreadySubscribed = notificationService.listActiveSubscriptions(uid, false).stream()
                    .anyMatch(s -> "TELEGRAM".equalsIgnoreCase(s.getChannel())
                            && chatId.equals(s.getTarget())
                            && loc.equals(s.getLocationCode()));
            if (!alreadySubscribed) {
                try {
                    notificationService.subscribe(uid, new SubscriptionRequestDto(loc, "TELEGRAM", chatId, lang));
                } catch (Exception ignored) {
                    // Do not fail login if auto-subscription cannot be created
                }
            }
        }

        if (isNewUser) {
            try {
                String welcome = "km".equals(lang)
                        ? "សូមស្វាគមន៍ " + displayName + "! គណនី Cambodia Weather របស់អ្នកត្រូវបានភ្ជាប់ជាមួយ Telegram ហើយ។"
                        : "Welcome " + displayName + "! Your Cambodia Weather account is connected with Telegram.";
                telegramBotClient.sendMessage(chatId, welcome);
            } catch (Exception ignored) {
                // Welcome message is best-effort
            }
        }

        String subject = user.getEmail() != null ? user.getEmail() : ("tg:" + chatId);
        String token = jwtService.generateToken(user.getId(), subject, user.getRole(), user.getTokenVersion());
        return toAuthResponse(user, token);
    }

    @Transactional
    public AuthResponseDto googleLogin(GoogleLoginRequestDto req) {
        JsonNode info = verifyGoogleIdToken(req.credential());
        String email = info.path("email").asString("").trim().toLowerCase();
        String name = info.path("name").asString("").trim();
        if (name.isBlank()) {
            name = email.contains("@") ? email.substring(0, email.indexOf('@')) : "Google User";
        }
        String lang = (req.preferredLang() != null && req.preferredLang().trim().equalsIgnoreCase("en")) ? "en" : "km";

        User user = userRepository.findByEmailIgnoreCase(email).orElse(null);
        if (user == null) {
            String role = (autoPromoteFirstAdmin && userRepository.count() == 0) ? "ROLE_ADMIN" : "ROLE_USER";
            user = userRepository.save(User.builder()
                    .email(email)
                    .emailVerified(true)
                    .fullName(name)
                    .passwordHash(passwordEncoder.encode("google-" + UUID.randomUUID()))
                    .role(role)
                    .preferredLang(lang)
                    .createdAt(OffsetDateTime.now())
                    .build());
        } else {
            accountService.proveEmailOwner(user);
            user = userRepository.save(user);
        }

        autoSubscribeEmail(user.getId(), email, req.locationCode(), lang);
        String token = jwtService.generateToken(user.getId(), email, user.getRole(), user.getTokenVersion());
        return toAuthResponse(user, token);
    }

    @Transactional
    public AuthResponseDto linkGoogleEmail(Long userId, GoogleLoginRequestDto req) {
        JsonNode info = verifyGoogleIdToken(req.credential());
        String email = info.path("email").asString("").trim().toLowerCase();
        String lang = (req.preferredLang() != null && req.preferredLang().trim().equalsIgnoreCase("en")) ? "en" : "km";

        User user = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.notFound("User not found"));

        if (user.getEmail() == null || user.getEmail().isBlank()) {
            var existing = userRepository.findByEmailIgnoreCase(email);
            if (existing.isPresent() && !existing.get().getId().equals(userId)) {
                throw new ApiException(HttpStatus.CONFLICT, "This email address is already linked to another account.");
            }
            user.setEmail(email);
        } else if (!user.getEmail().equalsIgnoreCase(email)) {
            throw new ApiException(HttpStatus.CONFLICT, "This Google account uses a different email address from your account.");
        }
        user.setEmailVerified(true);
        user = userRepository.save(user);
        autoSubscribeEmail(user.getId(), email, req.locationCode(), lang);
        return toAuthResponse(user, null);
    }

    private JsonNode verifyGoogleIdToken(String idToken) {
        JsonNode info;
        try {
            info = externalRestClient.get()
                    .uri("https://oauth2.googleapis.com/tokeninfo?id_token={token}", idToken.trim())
                    .retrieve()
                    .body(JsonNode.class);
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Invalid or expired Google sign-in token");
        }
        if (info == null || info.path("email").asString("").isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Google token did not contain an email address");
        }
        String verified = info.path("email_verified").asString("");
        if (!"true".equalsIgnoreCase(verified) && !info.path("email_verified").asBoolean(false)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Google account email is not verified");
        }
        if (googleClientId == null || googleClientId.isBlank()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Google Sign-In is not configured on the server");
        }
        String aud = info.path("aud").asString("");
        String iss = info.path("iss").asString("");
        if (!googleClientId.trim().equals(aud)
                || (!"https://accounts.google.com".equals(iss) && !"accounts.google.com".equals(iss))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Google token audience or issuer mismatch");
        }
        return info;
    }

    private void autoSubscribeEmail(Long userId, String email, String locationCode, String lang) {
        String loc = DataCleaner.normalizeAdminCode(locationCode);
        if (loc == null) return;
        boolean alreadySubscribed = notificationService.listActiveSubscriptions(userId, false).stream()
                .anyMatch(s -> "EMAIL".equalsIgnoreCase(s.getChannel())
                        && email.equalsIgnoreCase(s.getTarget())
                        && loc.equals(s.getLocationCode()));
        if (!alreadySubscribed) {
            try {
                notificationService.subscribe(userId, new SubscriptionRequestDto(loc, "EMAIL", email, lang));
            } catch (Exception ignored) {
                // Best-effort auto-subscription
            }
        }
    }

    @Transactional
    public AuthResponseDto completeTelegramBotLogin(String chatId, String displayName, String locationCode, String preferredLang) {
        String lang = (preferredLang != null && preferredLang.trim().equalsIgnoreCase("en")) ? "en" : "km";
        User user = userRepository.findByTelegramChatId(chatId).orElse(null);
        if (user == null) {
            String role = (autoPromoteFirstAdmin && userRepository.count() == 0) ? "ROLE_ADMIN" : "ROLE_USER";
            user = userRepository.save(User.builder()
                    .fullName(displayName)
                    .passwordHash(passwordEncoder.encode("tg-" + UUID.randomUUID()))
                    .role(role)
                    .preferredLang(lang)
                    .telegramChatId(chatId)
                    .createdAt(OffsetDateTime.now())
                    .build());
        } else if (user.getFullName() == null || user.getFullName().isBlank()) {
            user.setFullName(displayName);
            user = userRepository.save(user);
        }

        String loc = DataCleaner.normalizeAdminCode(locationCode);
        if (loc != null) {
            final Long uid = user.getId();
            boolean alreadySubscribed = notificationService.listActiveSubscriptions(uid, false).stream()
                    .anyMatch(s -> "TELEGRAM".equalsIgnoreCase(s.getChannel())
                            && chatId.equals(s.getTarget())
                            && loc.equals(s.getLocationCode()));
            if (!alreadySubscribed) {
                try {
                    notificationService.subscribe(uid, new SubscriptionRequestDto(loc, "TELEGRAM", chatId, lang));
                } catch (Exception ignored) {
                    // Best-effort auto-subscription
                }
            }
        }

        String subject = user.getEmail() != null ? user.getEmail() : ("tg:" + chatId);
        String token = jwtService.generateToken(user.getId(), subject, user.getRole(), user.getTokenVersion());
        return toAuthResponse(user, token);
    }

    @Transactional(noRollbackFor = ApiException.class)
    public AuthResponseDto linkTelegramChatId(Long userId, String chatId, String locationCode, String preferredLang) {
        String lang = (preferredLang != null && preferredLang.trim().equalsIgnoreCase("en")) ? "en" : "km";
        User user = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.notFound("User not found"));

        var existingOwner = userRepository.findByTelegramChatId(chatId);
        if (existingOwner.isPresent() && !existingOwner.get().getId().equals(userId)) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "This Telegram account is already linked to another user.");
        }
        if (user.getTelegramChatId() != null && !user.getTelegramChatId().isBlank()
                && !user.getTelegramChatId().equals(chatId)) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Only one Telegram account is allowed per account.");
        }

        if (user.getTelegramChatId() == null || user.getTelegramChatId().isBlank()) {
            user.setTelegramChatId(chatId);
            user = userRepository.save(user);
        }

        String loc = DataCleaner.normalizeAdminCode(locationCode);
        if (loc != null) {
            final Long uid = user.getId();
            boolean alreadySubscribed = notificationService.listActiveSubscriptions(uid, false).stream()
                    .anyMatch(s -> "TELEGRAM".equalsIgnoreCase(s.getChannel())
                            && chatId.equals(s.getTarget())
                            && loc.equals(s.getLocationCode()));
            if (!alreadySubscribed) {
                try {
                    notificationService.subscribe(uid, new SubscriptionRequestDto(loc, "TELEGRAM", chatId, lang));
                } catch (Exception ignored) {
                    // Best-effort auto-subscription
                }
            }
        }
        return toAuthResponse(user, null);
    }

    private void verifyTelegramSignature(TelegramLoginRequestDto req, String botToken) {
        long nowSeconds = Instant.now().getEpochSecond();
        if (req.authDate() == null || Math.abs(nowSeconds - req.authDate()) > 86400) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Telegram login session expired. Please try again.");
        }

        TreeMap<String, String> fields = new TreeMap<>();
        fields.put("auth_date", String.valueOf(req.authDate()));
        fields.put("id", String.valueOf(req.id()));
        if (req.firstName() != null && !req.firstName().isBlank()) fields.put("first_name", req.firstName());
        if (req.lastName() != null && !req.lastName().isBlank()) fields.put("last_name", req.lastName());
        if (req.username() != null && !req.username().isBlank()) fields.put("username", req.username());
        if (req.photoUrl() != null && !req.photoUrl().isBlank()) fields.put("photo_url", req.photoUrl());

        String dataCheckString = fields.entrySet().stream()
                .map(e -> e.getKey() + "=" + e.getValue())
                .reduce((a, b) -> a + "\n" + b)
                .orElse("");

        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            byte[] secretKey = sha256.digest(botToken.getBytes(StandardCharsets.UTF_8));
            Mac hmac = Mac.getInstance("HmacSHA256");
            hmac.init(new SecretKeySpec(secretKey, "HmacSHA256"));
            byte[] calculated = hmac.doFinal(dataCheckString.getBytes(StandardCharsets.UTF_8));
            String expectedHex = HexFormat.of().formatHex(calculated);
            byte[] expectedBytes = expectedHex.getBytes(StandardCharsets.UTF_8);
            byte[] actualBytes = req.hash().trim().toLowerCase().getBytes(StandardCharsets.UTF_8);
            if (!MessageDigest.isEqual(expectedBytes, actualBytes)) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "Invalid Telegram authentication signature");
            }
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to verify Telegram login signature");
        }
    }

    private String buildTelegramName(TelegramLoginRequestDto req) {
        String first = req.firstName() != null ? req.firstName().trim() : "";
        String last = req.lastName() != null ? req.lastName().trim() : "";
        String joined = (first + " " + last).trim();
        if (!joined.isBlank()) return joined;
        if (req.username() != null && !req.username().isBlank()) return "@" + req.username().trim();
        return "Telegram User " + req.id();
    }

    public AuthResponseDto getProfile(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.notFound("User not found"));
        return toAuthResponse(user, null);
    }

    public List<FavoriteLocation> getFavorites(Long userId) {
        return favoriteRepository.findByUserIdOrderByCreatedAtDesc(userId);
    }

    @Transactional
    public FavoriteLocation addFavorite(Long userId, FavoriteLocationRequestDto req) {
        // Serialize concurrent favorite additions per user to prevent TOCTOU quota bypass
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {}, "fav:" + userId);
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
                u.getPreferredLang(),
                Boolean.TRUE.equals(u.getEmailVerified())
        );
    }
}
