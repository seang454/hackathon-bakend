package rupp.co.weather.config.security;

import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import java.net.URI;

@Component
@Profile({"prod", "production"})
public class ProductionSettings {
    public ProductionSettings(Environment env) {
        if (env.matchesProfiles("dev", "local", "test")
                || env.getProperty("app.security.auto-promote-first-admin", Boolean.class, false)) {
            throw new IllegalStateException("Production cannot enable development profiles or first-user promotion");
        }
        requireSecret(env, "spring.datasource.password", "weather");
        if (env.getProperty("app.storage.minio.enabled", Boolean.class, false)) {
            requireSecret(env, "app.storage.minio.access-key", "minioadmin");
            requireSecret(env, "app.storage.minio.secret-key", "minioadmin123");
        }
        for (String origin : env.getRequiredProperty("app.security.cors.allowed-origins").split(",", -1)) {
            URI uri = URI.create(origin.trim());
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                    || !uri.getPath().isEmpty() || uri.getQuery() != null || uri.getFragment() != null) {
                throw new IllegalStateException("Configure explicit HTTPS origins without paths");
            }
        }
    }

    private static void requireSecret(Environment env, String key, String example) {
        String value = env.getRequiredProperty(key);
        if (value.isBlank() || example.equals(value.trim())) throw new IllegalStateException("Configure " + key);
    }
}
