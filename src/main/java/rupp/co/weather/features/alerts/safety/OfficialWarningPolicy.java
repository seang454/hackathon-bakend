package rupp.co.weather.features.alerts.safety;

import org.springframework.stereotype.Component;

import java.net.URI;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static rupp.co.weather.features.alerts.safety.AlertSuppressionReason.*;

/**
 * Policy for a warning issued by a responsible agency. Local rainfall is deliberately not an input: water
 * arriving from upstream floods places where no rain has fallen. No agency feed is connected yet, so nothing
 * in the application produces an {@link OfficialWarning} today.
 */
@Component
public class OfficialWarningPolicy {

    private static final Map<String, Set<String>> HOSTS = Map.of(
            "MOWRAM", Set.of("mowram.gov.kh", "cambodiameteo.com"),
            "NCDM", Set.of("ncdm.gov.kh"),
            "MRC", Set.of("mrcmekong.org"));

    public record OfficialWarning(String agency, String reference, String url, String locationCode,
                                  AlertSeverity severity, OffsetDateTime issuedAt, OffsetDateTime expiresAt) {
    }

    public Optional<AlertSuppressionReason> check(OfficialWarning w, String recipientLocation, OffsetDateTime now) {
        if (w == null || blank(w.reference()) || !trusted(w)) return Optional.of(UNTRUSTED_OFFICIAL_SOURCE);
        if (w.severity() == null) return Optional.of(INVALID_SEVERITY);
        if (w.issuedAt() == null || w.expiresAt() == null) return Optional.of(MISSING_TIMESTAMP);
        if (w.issuedAt().isAfter(now.plus(Duration.ofMinutes(5)))) return Optional.of(FUTURE_TIMESTAMP);
        if (!w.expiresAt().isAfter(now)) return Optional.of(STALE_EVIDENCE);
        // A warning for a province covers its communes; a warning for one commune covers only that commune.
        if (blank(w.locationCode()) || recipientLocation == null || !recipientLocation.startsWith(w.locationCode())) {
            return Optional.of(SCOPE_MISMATCH);
        }
        return Optional.empty();
    }

    private static boolean trusted(OfficialWarning w) {
        Set<String> allowed = w.agency() == null ? null : HOSTS.get(w.agency());
        if (allowed == null || w.url() == null) return false;
        try {
            URI uri = URI.create(w.url());
            return "https".equals(uri.getScheme()) && uri.getHost() != null
                    && allowed.stream().anyMatch(h -> uri.getHost().equals(h) || uri.getHost().endsWith("." + h));
        } catch (IllegalArgumentException malformed) {
            return false;
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
