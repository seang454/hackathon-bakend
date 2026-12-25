package rupp.co.weather.config.security;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import rupp.co.weather.features.apiaccess.ApiKeyFilter;

import java.util.Arrays;
import java.util.List;

@Configuration
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final AuthRateLimitFilter authRateLimitFilter;
    private final ApiKeyFilter apiKeyFilter;

    @Value("${app.security.cors.allowed-origins:http://localhost:3000,http://localhost:5173}")
    private String allowedOrigins;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/api/v1/admin/**",
                                "/api/v1/ai/documents",
                                "/api/v1/ai/documents/**",
                                "/api/v1/alerts/evaluate",
                                "/api/v1/notifications/test",
                                "/swagger-ui.html",
                                "/swagger-ui/**",
                                "/v3/api-docs/**",
                                "/actuator/caches",
                                "/actuator/info"
                        ).hasRole("ADMIN")
                        .requestMatchers(
                                "/api/v1/alerts/rules",
                                "/api/v1/alerts/rules/**",
                                "/api/v1/auth/me",
                                "/api/v1/auth/google/link",
                                "/api/v1/auth/favorites/**",
                                "/api/v1/auth/email/**",
                                "/api/v1/auth/account/**",
                                "/api/v1/auth/api-keys",
                                "/api/v1/auth/api-keys/**",
                                "/api/v1/billing/subscription",
                                "/api/v1/billing/checkout",
                                "/api/v1/billing/pending",
                                "/api/v1/billing/verify/**",
                                "/api/v1/billing/cancel/**",
                                "/api/v1/notifications/subscribe",
                                "/api/v1/notifications/subscriptions/**",
                                "/api/v1/notifications/logs",
                                "/api/v1/ai/history"
                        ).authenticated()
                        .requestMatchers(org.springframework.http.HttpMethod.GET, ApiKeyFilter.PATH + "**").hasAuthority(ApiKeyFilter.AUTHORITY)
                        .requestMatchers(org.springframework.http.HttpMethod.POST, ApiKeyFilter.PATH + "ai/ask").hasAuthority(ApiKeyFilter.AUTHORITY)
                        .dispatcherTypeMatchers(jakarta.servlet.DispatcherType.ASYNC, jakarta.servlet.DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/error").permitAll()
                        .requestMatchers(org.springframework.http.HttpMethod.GET,
                                "/api/v1/weather/**", "/api/v1/locations/**", "/api/v1/map/**",
                                "/api/v1/agriculture/**", "/api/v1/analytics/**", "/api/v1/alerts",
                                "/api/v1/alerts/flood-risk", "/api/v1/billing/plans",
                                "/api/v1/ai/sources/**",
                                "/api/v1/auth/telegram/status/**").permitAll()
                        .requestMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/auth/register",
                                "/api/v1/auth/login", "/api/v1/auth/google", "/api/v1/auth/telegram",
                                "/api/v1/auth/telegram/start", "/api/v1/auth/telegram/webhook",
                                "/api/v1/auth/password/forgot", "/api/v1/auth/password/reset",
                                "/api/v1/ai/ask", "/api/v1/ai/ask-stream").permitAll()
                        .anyRequest().denyAll()
                )
                .addFilterBefore(authRateLimitFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(apiKeyFilter, JwtAuthenticationFilter.class)
                .build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(Arrays.stream(allowedOrigins.split(",")).map(String::trim).toList());
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setAllowCredentials(true);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}
