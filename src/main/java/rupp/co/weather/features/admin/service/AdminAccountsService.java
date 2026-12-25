package rupp.co.weather.features.admin.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.admin.dto.PageDto;

import java.time.OffsetDateTime;
import java.util.Set;

/** Read-only lists of accounts and payments. Passwords, Telegram numbers, QR codes and bank replies are never included. */
@Service
@RequiredArgsConstructor
public class AdminAccountsService {

    private static final int SIZE = 20;
    private static final int LAST_PAGE = 100_000;
    private static final Set<String> STATUSES = Set.of("PENDING", "PAID", "EXPIRED");

    private final JdbcTemplate jdbc;

    public record UserRow(long id, String fullName, String email, String phone, Boolean emailVerified, boolean telegramLinked,
                          String role, String planCode, OffsetDateTime planEndsAt, OffsetDateTime createdAt) {}

    public record PaymentRow(long id, long userId, String fullName, String contact, String planCode, double amount,
                             String currency, String status, OffsetDateTime createdAt, OffsetDateTime paidAt,
                             /** Name of the administrator who confirmed it by hand, otherwise null. */
                             String confirmedBy,
                             /** Set while the buyer says they have paid and Bakong gives no answer. */
                             OffsetDateTime buyerPaidAt) {}

    public PageDto<UserRow> users(String search, int page) {
        String text = search == null ? "" : search.trim();
        String like = "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        String where = " WHERE (? = '' OR u.id::text = ? OR u.full_name ILIKE ? OR u.email ILIKE ? OR u.phone ILIKE ?)";
        long total = jdbc.queryForObject("SELECT count(*) FROM users u" + where, Long.class, text, text, like, like, like);
        int at = clamp(page);
        var rows = jdbc.query("""
                SELECT u.id, u.full_name, u.email, u.phone, u.email_verified, u.telegram_chat_id IS NOT NULL AS telegram_linked,
                       u.role, s.plan_code, s.expires_at, u.created_at
                FROM users u LEFT JOIN LATERAL (
                    SELECT b.plan_code, b.expires_at FROM user_subscriptions b JOIN subscription_plans p ON p.code = b.plan_code
                    WHERE b.user_id = u.id AND b.status = 'ACTIVE' AND b.expires_at > now()
                    ORDER BY p.price_usd DESC, b.expires_at DESC LIMIT 1) s ON TRUE
                """ + where + " ORDER BY u.id DESC LIMIT " + SIZE + " OFFSET ?",
                (rs, i) -> new UserRow(rs.getLong("id"), rs.getString("full_name"), rs.getString("email"), rs.getString("phone"),
                        rs.getObject("email_verified", Boolean.class), rs.getBoolean("telegram_linked"), rs.getString("role"),
                        rs.getString("plan_code"), rs.getObject("expires_at", OffsetDateTime.class),
                        rs.getObject("created_at", OffsetDateTime.class)),
                text, text, like, like, like, (long) at * SIZE);
        return new PageDto<>(total, at, SIZE, rows);
    }

    public PageDto<PaymentRow> payments(String status, int page) {
        String wanted = status == null ? "" : status.trim().toUpperCase(java.util.Locale.ROOT);
        if (!wanted.isEmpty() && !STATUSES.contains(wanted)) throw ApiException.badRequest("Unknown payment status");
        long total = jdbc.queryForObject("SELECT count(*) FROM payment_transactions WHERE ? = '' OR status = ?", Long.class, wanted, wanted);
        int at = clamp(page);
        var rows = jdbc.query("""
                SELECT p.id, p.user_id, u.full_name, coalesce(u.email, u.phone) AS contact, p.plan_code, p.amount, p.currency,
                       p.status, p.created_at, p.paid_at, a.full_name AS confirmed_by,
                       CASE WHEN p.status <> 'PAID' THEN p.buyer_paid_at END AS to_check
                FROM payment_transactions p JOIN users u ON u.id = p.user_id LEFT JOIN users a ON a.id = p.confirmed_by
                WHERE ? = '' OR p.status = ? ORDER BY (p.buyer_paid_at IS NULL OR p.status = 'PAID'), p.id DESC LIMIT %d OFFSET ?
                """.formatted(SIZE),
                (rs, i) -> new PaymentRow(rs.getLong("id"), rs.getLong("user_id"), rs.getString("full_name"), rs.getString("contact"),
                        rs.getString("plan_code"), rs.getDouble("amount"), rs.getString("currency"), rs.getString("status"),
                        rs.getObject("created_at", OffsetDateTime.class), rs.getObject("paid_at", OffsetDateTime.class),
                        rs.getString("confirmed_by"), rs.getObject("to_check", OffsetDateTime.class)),
                wanted, wanted, (long) at * SIZE);
        return new PageDto<>(total, at, SIZE, rows);
    }

    private static int clamp(int page) {
        return Math.min(LAST_PAGE, Math.max(0, page));
    }
}
