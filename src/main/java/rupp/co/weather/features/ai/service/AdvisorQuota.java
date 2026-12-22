package rupp.co.weather.features.ai.service;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import rupp.co.weather.common.exceptions.ApiException;
import rupp.co.weather.features.ai.domain.AiConversation;
import rupp.co.weather.features.ai.repository.AiConversationRepository;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AdvisorQuota {
    private final JdbcTemplate jdbc;
    private final AiConversationRepository history;

    @Transactional
    public UUID reserve(String key, int limit) {
        // Serialize admission only, never the remote generation call.
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {}, key);
        long used = jdbc.queryForObject("""
                SELECT (SELECT count(*) FROM ai_conversations WHERE client_key = ?
                        AND created_at >= date_trunc('day', now(), 'Asia/Phnom_Penh'))
                     + (SELECT count(*) FROM ai_usage_reservations WHERE client_key = ? AND expires_at > now())
                """, Long.class, key, key);
        if (used >= limit) throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "Daily AI Advisor limit reached");
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO ai_usage_reservations(id,client_key) VALUES (?,?)", id, key);
        return id;
    }

    @Transactional
    public void complete(UUID id, AiConversation answer) {
        int removed = jdbc.update("""
                DELETE FROM ai_usage_reservations WHERE id=? AND client_key=? AND expires_at>now()
                """, id, answer.getClientKey());
        if (removed != 1) throw ApiException.serviceUnavailable("AI reservation expired");
        history.save(answer);
    }

    public void release(UUID id) {
        jdbc.update("DELETE FROM ai_usage_reservations WHERE id=?", id);
    }

    @Scheduled(fixedDelay = 300000)
    public void prune() {
        jdbc.update("DELETE FROM ai_usage_reservations WHERE expires_at <= now()");
    }
}
