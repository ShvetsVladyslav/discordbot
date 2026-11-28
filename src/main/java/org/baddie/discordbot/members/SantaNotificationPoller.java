package org.baddie.discordbot.members;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
@ConditionalOnProperty(prefix = "service.event", name = "santa-poll-enabled", havingValue = "true")
public class SantaNotificationPoller {
    private static final Logger log = LoggerFactory.getLogger(SantaNotificationPoller.class);
    private static final int MAX_BATCHES_PER_POLL = 12;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final AtomicBoolean polling = new AtomicBoolean();
    private final HttpRequest request;

    public SantaNotificationPoller(@Value("${service.event.site-url}") String siteUrl,
            @Value("${service.event.notification-key}") String key,
            @Value("${service.event.site-access-token:}") String siteToken) {
        if (key.isBlank()) throw new IllegalArgumentException("EVENT_NOTIFICATION_KEY must be configured for Santa polling");
        var builder = HttpRequest.newBuilder(siteOrigin(siteUrl).resolve("/internal/secret-santa/notifications"))
                .timeout(Duration.ofSeconds(25)).header("X-Event-Notification-Key", key)
                .POST(HttpRequest.BodyPublishers.noBody());
        if (!siteToken.isBlank()) builder.header("OAI-Sites-Authorization", "Bearer " + siteToken);
        this.request = builder.build();
    }

    @Scheduled(fixedDelayString = "${service.event.santa-poll-interval-ms:300000}")
    public void poll() {
        if (!polling.compareAndSet(false, true)) return;
        pollBatch(MAX_BATCHES_PER_POLL).whenComplete((response, failure) -> {
            try {
                if (failure != null) {
                    log.warn("Santa notification poll failed: {}", failure.getClass().getSimpleName());
                } else if (response.statusCode() != 204) {
                    log.warn("Santa notification poll returned HTTP {}", response.statusCode());
                }
            } finally {
                polling.set(false);
            }
        });
    }

    private CompletableFuture<HttpResponse<Void>> pollBatch(int remaining) {
        return client.sendAsync(request, HttpResponse.BodyHandlers.discarding()).thenCompose(response -> {
            boolean pending = response.headers().firstValue("X-Santa-Notifications-Pending").filter("1"::equals).isPresent();
            if (response.statusCode() == 204 && pending && remaining > 1) {
                return pollBatch(remaining - 1);
            }
            return CompletableFuture.completedFuture(response);
        });
    }

    static URI siteOrigin(String value) {
        try {
            URI uri = URI.create(value);
            if ("https".equals(uri.getScheme()) && uri.getHost() != null && uri.getRawUserInfo() == null
                    && uri.getRawQuery() == null && uri.getRawFragment() == null
                    && (uri.getPath().isEmpty() || "/".equals(uri.getPath()))) return uri;
        } catch (IllegalArgumentException ignored) {
            // The configured URL can contain credentials, so keep it out of the error.
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Event site URL is not configured");
    }
}
