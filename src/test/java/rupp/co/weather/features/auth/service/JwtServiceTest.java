package rupp.co.weather.features.auth.service;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class JwtServiceTest {

    @Test
    void generateAndVerifyTokenWorksAndRejectsTampering() {
        JwtService jwtService = new JwtService(new ObjectMapper());
        ReflectionTestUtils.setField(jwtService, "secret", "test-secret-key-at-least-32-characters-long");
        ReflectionTestUtils.setField(jwtService, "expirationMs", 3600_000L);

        String token = jwtService.generateToken(42L, "farmer@cambodia.kh", "ROLE_ADMIN", 0);
        assertNotNull(token);

        JwtService.JwtPrincipal principal = jwtService.verifyAndParse(token);
        assertNotNull(principal);
        assertEquals(42L, principal.userId());
        assertEquals("farmer@cambodia.kh", principal.subject());
        assertEquals("ROLE_ADMIN", principal.role());

        assertNull(jwtService.verifyAndParse(token + "tampered"));
    }
}
