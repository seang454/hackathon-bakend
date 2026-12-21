package rupp.co.weather.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Shared RestClient beans backed by Java HttpClient (bypasses curl-style Cloudflare blocks on DataEF).
 */
@Configuration
public class RestClientConfig {

    @Bean
    public RestClient dataEfRestClient(
            RestClient.Builder builder,
            @Value("${app.dataef.base-url:https://data.mef.gov.kh}") String baseUrl,
            @Value("${app.dataef.connect-timeout-ms:5000}") int connectTimeoutMs,
            @Value("${app.dataef.read-timeout-ms:15000}") int readTimeoutMs
    ) {
        return builder
                .baseUrl(baseUrl)
                .requestFactory(jdkRequestFactory(connectTimeoutMs, readTimeoutMs))
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .build();
    }

    @Bean
    public RestClient openMeteoRestClient(
            RestClient.Builder builder,
            @Value("${app.open-meteo.forecast-url:https://api.open-meteo.com}") String baseUrl,
            @Value("${app.open-meteo.connect-timeout-ms:5000}") int connectTimeoutMs,
            @Value("${app.open-meteo.read-timeout-ms:15000}") int readTimeoutMs
    ) {
        return builder
                .baseUrl(baseUrl)
                .requestFactory(jdkRequestFactory(connectTimeoutMs, readTimeoutMs))
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .build();
    }

    @Bean
    public RestClient externalRestClient(RestClient.Builder builder) {
        return builder
                .requestFactory(jdkRequestFactory(5_000, 20_000))
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .build();
    }

    private JdkClientHttpRequestFactory jdkRequestFactory(int connectTimeoutMs, int readTimeoutMs) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        return factory;
    }
}
