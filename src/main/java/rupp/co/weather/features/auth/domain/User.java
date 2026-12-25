package rupp.co.weather.features.auth.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.OffsetDateTime;

@Entity
@Table(name = "users")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(unique = true, length = 150)
    private String email;

    @Column(unique = true, length = 32)
    private String phone;

    @Column(name = "full_name", nullable = false, length = 150)
    private String fullName;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Column(nullable = false, length = 30)
    private String role; // ROLE_USER | ROLE_FARMER | ROLE_ADMIN

    @Column(name = "preferred_lang", nullable = false, length = 8)
    private String preferredLang;

    /** Null for accounts that are older than email checks. */
    @Column(name = "email_verified")
    private Boolean emailVerified;

    /** A login token is only accepted while it carries this number, so raising it signs out every device. */
    @Column(name = "token_version", nullable = false)
    private int tokenVersion;

    @Column(name = "telegram_chat_id", length = 64)
    private String telegramChatId;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;
}
