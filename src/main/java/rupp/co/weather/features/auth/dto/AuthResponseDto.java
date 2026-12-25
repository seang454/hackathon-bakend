package rupp.co.weather.features.auth.dto;

public record AuthResponseDto(
        String token,
        Long userId,
        String fullName,
        String email,
        String phone,
        String role,
        String preferredLang,
        boolean emailVerified
) {
}
