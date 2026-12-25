package rupp.co.weather.features.apiaccess;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Checks the X-Api-Key header. It runs for the open data addresses only, so a key opens nothing else. */
@Component
@RequiredArgsConstructor
public class ApiKeyFilter extends OncePerRequestFilter {

    public static final String PATH = "/api/v1/open/";
    public static final String AUTHORITY = "API_KEY";
    static final int PER_MINUTE = 60;

    /** Who sent the request. Never the same type as a signed-in person, so a key cannot act as one. */
    public record Caller(long keyId, long userId) {}

    private final ApiKeyService keys;
    private final Cache<Long, AtomicInteger> minute = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(1)).maximumSize(10_000).build();

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith(PATH);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String key = request.getHeader("X-Api-Key");
        ApiKeyService.KeyOwner owner = key == null ? null : keys.find(key.trim());
        if (owner == null) {
            refuse(response, 401, "Send a valid key in the X-Api-Key header.");
            return;
        }
        if (owner.dailyLimit() == null) {
            refuse(response, 403, "The plan for this key has ended or does not include API access.");
            return;
        }
        if (minute.get(owner.userId(), id -> new AtomicInteger()).incrementAndGet() > PER_MINUTE) {
            response.setHeader("Retry-After", "60");
            refuse(response, 429, "Too many requests. The limit is " + PER_MINUTE + " a minute.");
            return;
        }
        int left = keys.countRequest(owner);
        response.setHeader("X-Daily-Limit", String.valueOf(owner.dailyLimit()));
        response.setHeader("X-Daily-Remaining", String.valueOf(Math.max(0, left)));
        if (left < 0) {
            refuse(response, 429, "The daily limit is used up. It starts again at midnight, Cambodia time.");
            return;
        }
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new Caller(owner.keyId(), owner.userId()), null, List.of(new SimpleGrantedAuthority(AUTHORITY))));
        chain.doFilter(request, response);
    }

    private static void refuse(HttpServletResponse response, int status, String detail) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getWriter().write("{\"status\":" + status + ",\"detail\":\"" + detail + "\"}");
    }
}
