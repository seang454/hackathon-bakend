package rupp.co.weather.features.apiaccess;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import rupp.co.weather.common.exceptions.ApiException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Collectors;

/** Secret keys that let a customer's own system read weather data, for as long as the plan with API access runs. */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApiKeyService {

    static final int MAX_KEYS = 5;
    /** AI questions through the API for one account. Separate from the website, because an app asks much faster than a person. */
    static final int AI_DAILY = 100;
    private static final String PREFIX = "cwk_";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String TODAY = "(now() AT TIME ZONE 'Asia/Phnom_Penh')::date";

    /** Administrators may use the API without a plan, so that it can be tested and shown before it is sold. */
    private static final String PLAN_LIMIT = """
            (SELECT max(p.api_daily_limit) FROM subscription_plans p WHERE p.api_access AND (u.role = 'ROLE_ADMIN'
                OR EXISTS (SELECT 1 FROM user_subscriptions s WHERE s.user_id = u.id AND s.plan_code = p.code
                           AND s.status = 'ACTIVE' AND s.expires_at > now())))""";

    private final JdbcTemplate jdbc;

    public record KeyDto(long id, String name, String prefix, OffsetDateTime createdAt, OffsetDateTime lastUsedAt) {}

    public record OverviewDto(boolean allowed, int dailyLimit, int usedToday, int aiDailyLimit, int aiUsedToday, int maxKeys,
                              List<KeyDto> keys) {}

    /** One account with keys, as an administrator sees it. */
    public record CustomerDto(long userId, String fullName, String contact, boolean allowed, int dailyLimit,
                              int usedToday, long usedLast30Days, List<KeyDto> keys) {}

    /** The only time the full key leaves the server. */
    public record NewKeyDto(long id, String name, String key) {}

    /** dailyLimit is null when the plan has ended. */
    record KeyOwner(long keyId, long userId, Integer dailyLimit) {}

    public OverviewDto overview(Long userId) {
        Integer limit = planLimit(userId);
        int used = jdbc.queryForList("SELECT requests FROM api_usage WHERE user_id = ? AND day = " + TODAY, Integer.class, userId)
                .stream().findFirst().orElse(0);
        var keys = jdbc.query("SELECT * FROM api_keys WHERE user_id = ? AND revoked_at IS NULL ORDER BY id",
                (rs, i) -> keyOf(rs), userId);
        int aiUsed = jdbc.queryForObject("SELECT count(*) FROM ai_conversations WHERE client_key = ? AND created_at >= date_trunc('day', now(), 'Asia/Phnom_Penh')",
                Integer.class, "api:" + userId);
        return new OverviewDto(limit != null, limit == null ? 0 : limit, used, limit == null ? 0 : AI_DAILY, aiUsed, MAX_KEYS, keys);
    }

    @Transactional
    public NewKeyDto create(Long userId, String name) {
        // Two requests at the same time must not get past the limit.
        jdbc.queryForList("SELECT id FROM users WHERE id = ? FOR UPDATE", Long.class, userId);
        if (planLimit(userId) == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Your plan does not include API access. · គម្រោងរបស់អ្នកមិនរួមបញ្ចូលការប្រើ API ទេ។");
        }
        int existing = jdbc.queryForObject("SELECT count(*) FROM api_keys WHERE user_id = ? AND revoked_at IS NULL", Integer.class, userId);
        if (existing >= MAX_KEYS) {
            throw new ApiException(HttpStatus.CONFLICT, "You already have 5 keys. Delete one first. · អ្នកមានសោ ៥ រួចហើយ។ សូមលុបមួយសិន។");
        }
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        String key = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        String clean = name.trim();
        Long id = jdbc.queryForObject("INSERT INTO api_keys (user_id, name, key_prefix, key_hash) VALUES (?, ?, ?, ?) RETURNING id",
                Long.class, userId, clean, key.substring(0, 10), hash(key));
        return new NewKeyDto(id, clean, key);
    }

    public void revoke(Long userId, long keyId) {
        if (jdbc.update("UPDATE api_keys SET revoked_at = now() WHERE id = ? AND user_id = ? AND revoked_at IS NULL", keyId, userId) == 0) {
            throw ApiException.notFound("Key not found");
        }
    }

    public void revokeAsAdmin(Long adminId, long keyId) {
        if (jdbc.update("UPDATE api_keys SET revoked_at = now() WHERE id = ? AND revoked_at IS NULL", keyId) == 0) {
            throw ApiException.notFound("Key not found");
        }
        log.info("Administrator {} cancelled API key {}", adminId, keyId);
    }

    /** The 200 busiest accounts that have a working or paused key. */
    public List<CustomerDto> customers() {
        var keys = jdbc.query("SELECT * FROM api_keys WHERE revoked_at IS NULL ORDER BY id",
                        (rs, i) -> java.util.Map.entry(rs.getLong("user_id"), keyOf(rs))).stream()
                .collect(Collectors.groupingBy(java.util.Map.Entry::getKey,
                        Collectors.mapping(java.util.Map.Entry::getValue, Collectors.toList())));
        return jdbc.query("""
                SELECT u.id, u.full_name, coalesce(u.email, u.phone) AS contact, %s AS daily_limit,
                       coalesce((SELECT a.requests FROM api_usage a WHERE a.user_id = u.id AND a.day = %s), 0) AS today,
                       coalesce((SELECT sum(a.requests) FROM api_usage a WHERE a.user_id = u.id AND a.day > %s - 30), 0) AS month
                FROM users u WHERE EXISTS (SELECT 1 FROM api_keys k WHERE k.user_id = u.id AND k.revoked_at IS NULL)
                ORDER BY today DESC, month DESC, u.id LIMIT 200
                """.formatted(PLAN_LIMIT, TODAY, TODAY), (rs, i) -> {
            Integer limit = rs.getObject("daily_limit", Integer.class);
            long id = rs.getLong("id");
            return new CustomerDto(id, rs.getString("full_name"), rs.getString("contact"), limit != null, limit == null ? 0 : limit,
                    rs.getInt("today"), rs.getLong("month"), keys.getOrDefault(id, List.of()));
        });
    }

    private static KeyDto keyOf(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new KeyDto(rs.getLong("id"), rs.getString("name"), rs.getString("key_prefix"),
                rs.getObject("created_at", OffsetDateTime.class), rs.getObject("last_used_at", OffsetDateTime.class));
    }

    /** Null when the key is unknown or deleted. */
    KeyOwner find(String key) {
        if (!key.startsWith(PREFIX) || key.length() > 100) return null;
        return jdbc.query("""
                SELECT k.id, k.user_id, %s AS daily_limit FROM api_keys k JOIN users u ON u.id = k.user_id
                WHERE k.key_hash = ? AND k.revoked_at IS NULL
                """.formatted(PLAN_LIMIT),
                (rs, i) -> new KeyOwner(rs.getLong("id"), rs.getLong("user_id"), rs.getObject("daily_limit", Integer.class)),
                hash(key)).stream().findFirst().orElse(null);
    }

    /** Counts one request and returns how many are left today, or -1 when the limit is already used. */
    int countRequest(KeyOwner owner) {
        if (owner.dailyLimit() <= 0) return -1;
        var used = jdbc.queryForList("INSERT INTO api_usage AS a (user_id, day, requests) VALUES (?, " + TODAY + ", 1) "
                + "ON CONFLICT (user_id, day) DO UPDATE SET requests = a.requests + 1 WHERE a.requests < ? RETURNING requests",
                Integer.class, owner.userId(), owner.dailyLimit());
        if (used.isEmpty()) return -1;
        jdbc.update("UPDATE api_keys SET last_used_at = now() WHERE id = ? AND (last_used_at IS NULL OR last_used_at < now() - interval '1 minute')", owner.keyId());
        return owner.dailyLimit() - used.getFirst();
    }

    private Integer planLimit(Long userId) {
        return jdbc.queryForList("SELECT " + PLAN_LIMIT + " FROM users u WHERE u.id = ?", Integer.class, userId).getFirst();
    }

    /** The key is 256 random bits, so a plain hash is enough and keeps each request fast. */
    private static String hash(String key) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
