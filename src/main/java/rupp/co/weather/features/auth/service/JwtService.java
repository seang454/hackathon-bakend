package rupp.co.weather.features.auth.service;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

/**
 * Lightweight HS256 JWT issuer and verifier using standard JDK HmacSHA256.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class JwtService {

    private static final String DEFAULT_DEV_SECRET = "change-this-secret-key-in-production-min-32-chars";
    private static final String HEADER_B64 = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));

    private final ObjectMapper objectMapper;

    @Value("${app.security.jwt.secret:change-this-secret-key-in-production-min-32-chars}")
    private String secret;

    @Value("${app.security.jwt.expiration-ms:86400000}")
    private long expirationMs;

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.core.env.Environment environment;

    @PostConstruct
    void validateSecret() {
        if (secret == null || secret.isBlank() || DEFAULT_DEV_SECRET.equals(secret.trim())) {
            if (!environment.matchesProfiles("dev", "test", "local") || environment.matchesProfiles("prod", "production")) {
                throw new IllegalStateException("A deployment-specific JWT_SECRET is required");
            }
            byte[] random = new byte[48];
            new java.security.SecureRandom().nextBytes(random);
            secret = Base64.getEncoder().encodeToString(random);
            log.warn("Using ephemeral development signing key. Sessions expire on restart.");
        }
        if (secret.trim().length() < 32 || expirationMs < 1000) {
            throw new IllegalStateException("Invalid JWT secret length or lifetime");
        }
    }

    public record JwtPrincipal(Long userId, String subject, String role, int version) {}

    public String generateToken(Long userId, String subject, String role, int version) {
        long nowSec = Instant.now().getEpochSecond();
        long expSec = nowSec + (expirationMs / 1000L);
        Map<String, Object> payload = Map.of(
                "uid", userId,
                "sub", subject,
                "role", role,
                "ver", version,
                "iat", nowSec,
                "exp", expSec
        );
        String payloadB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(objectMapper.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8));
        String signingInput = HEADER_B64 + "." + payloadB64;
        String sigB64 = sign(signingInput);
        return signingInput + "." + sigB64;
    }

    public JwtPrincipal verifyAndParse(String token) {
        try {
            String[] parts = token.split("\\.", -1);
            if (parts.length != 3 || !HEADER_B64.equals(parts[0])) return null;
            String expectedSig = sign(parts[0] + "." + parts[1]);
            if (!MessageDigest.isEqual(
                    expectedSig.getBytes(StandardCharsets.UTF_8),
                    parts[2].getBytes(StandardCharsets.UTF_8))) {
                return null;
            }
            byte[] payloadBytes = Base64.getUrlDecoder().decode(parts[1]);
            JsonNode node = objectMapper.readTree(payloadBytes);
            long exp = node.path("exp").asLong(0);
            if (exp <= Instant.now().getEpochSecond() || !node.path("uid").isIntegralNumber()
                    || node.path("uid").asLong() <= 0 || node.path("sub").asString("").isBlank()
                    || !java.util.Set.of("ROLE_ADMIN", "ROLE_USER").contains(node.path("role").asString(""))) {
                return null;
            }
            return new JwtPrincipal(
                    node.path("uid").asLong(),
                    node.path("sub").asString(),
                    node.path("role").asString("ROLE_USER"),
                    node.path("ver").asInt(0)
            );
        } catch (Exception ex) {
            return null;
        }
    }

    private String sign(String input) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] raw = mac.doFinal(input.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to sign JWT", ex);
        }
    }
}
