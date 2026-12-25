package rupp.co.weather.features.auth.service;

import rupp.co.weather.common.exceptions.ApiException;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/** Rules for new passwords. Existing passwords keep working. */
final class PasswordRules {

    static final int MIN_LENGTH = 10;
    /** BCrypt cannot use more than 72 bytes. */
    private static final int MAX_BYTES = 72;
    private static final Set<String> COMMON = Set.of("1234567890", "12345678910", "0123456789", "0987654321", "1111111111",
            "0000000000", "password12", "password123", "password1234", "passwordpassword", "qwertyuiop", "qwerty12345",
            "iloveyou123", "administrator", "cambodia123", "cambodia1234", "cambodia2026", "phnompenh123");

    private PasswordRules() {}

    static void check(String password, String email) {
        if (password == null || password.length() < MIN_LENGTH) {
            throw ApiException.badRequest("Use a password with at least 10 characters. · សូមប្រើពាក្យសម្ងាត់យ៉ាងតិច ១០ តួ។");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw ApiException.badRequest("This password is too long. · ពាក្យសម្ងាត់នេះវែងពេក។");
        }
        if (COMMON.contains(password.toLowerCase(Locale.ROOT)) || password.chars().distinct().count() < 3
                || password.equalsIgnoreCase(email)) {
            throw ApiException.badRequest("This password is too easy to guess. · ពាក្យសម្ងាត់នេះងាយទាយពេក។");
        }
    }
}
