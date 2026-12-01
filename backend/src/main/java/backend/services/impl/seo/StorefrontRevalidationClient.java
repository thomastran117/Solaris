package backend.services.impl.seo;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Tells the Next.js storefront to drop cached pages after a catalog change: POSTs cache tags
 * (e.g. {@code product:<id>}, {@code collection:<slug>}) to its secret-protected revalidate
 * route. The storefront's 60 s ISR window stays the backstop, so a failed call only delays an
 * update — callers decide whether to retry.
 *
 * <p>The target URL comes from configuration only (never from request data), so this cannot be
 * steered at other hosts. Disabled when the URL or secret is blank. The secret is never logged.
 */
@Component
public class StorefrontRevalidationClient {

    private static final Logger log = LoggerFactory.getLogger(StorefrontRevalidationClient.class);
    static final String SECRET_HEADER = "x-revalidate-secret";
    /** Upper bound per request; larger tag sets are split. */
    static final int MAX_TAGS_PER_REQUEST = 200;

    private final URI endpoint;
    private final String secret;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    @Autowired // the package-private constructor injects a test HttpClient
    public StorefrontRevalidationClient(
            @Value("${app.storefront.revalidate-url:}") String url,
            @Value("${app.storefront.revalidate-secret:}") String secret,
            ObjectMapper objectMapper) {
        this(url, secret, objectMapper, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
    }

    StorefrontRevalidationClient(String url, String secret, ObjectMapper objectMapper, HttpClient httpClient) {
        this.endpoint = url == null || url.isBlank() ? null : URI.create(url.trim());
        this.secret = secret == null ? "" : secret.trim();
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
    }

    public boolean isEnabled() {
        return endpoint != null && !secret.isEmpty();
    }

    /**
     * Revalidates {@code tags}. Throws on a transport error or a non-2xx answer so a Kafka
     * consumer can retry; a no-op when disabled or when there is nothing to send.
     */
    public void revalidate(Collection<String> tags) throws Exception {
        if (!isEnabled() || tags == null || tags.isEmpty()) return;
        List<String> sorted = List.copyOf(new TreeSet<>(tags));
        for (int i = 0; i < sorted.size(); i += MAX_TAGS_PER_REQUEST) {
            post(sorted.subList(i, Math.min(i + MAX_TAGS_PER_REQUEST, sorted.size())));
        }
    }

    /** Best-effort variant for after-commit hooks: logs instead of throwing. */
    public void revalidateQuietly(Collection<String> tags) {
        try {
            revalidate(tags);
        } catch (Exception e) {
            log.warn("[STOREFRONT] Revalidation of {} tag(s) failed; pages refresh within the ISR window: {}",
                    tags.size(), e.getMessage());
        }
    }

    private void post(List<String> tags) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .header(SECRET_HEADER, secret)
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(Map.of("tags", tags))))
                .build();
        HttpResponse<Void> response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException("Storefront revalidation answered HTTP " + response.statusCode());
        }
    }
}
