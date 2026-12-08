package backend.kafka.producers;

import backend.events.activity.BundleChangedEvent;
import backend.events.activity.ChangeType;
import backend.events.activity.ProductChangedEvent;
import backend.models.core.SearchIndexOutbox;
import backend.repositories.SearchIndexOutboxRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Drains {@code search_index_outbox} to Kafka.
 *
 * <p>Each tick claims a batch of due rows with {@code FOR UPDATE SKIP LOCKED} (safe across
 * instances), coalesces them per aggregate, publishes one keyed message per aggregate and waits
 * for the broker acknowledgement before stamping {@code published_at}. A failed send leaves the
 * rows pending with exponential backoff — rows are never dropped, so an outage only delays
 * convergence. After the first failure in a batch the remaining aggregates are backed off without
 * being attempted, so a broker outage costs one producer timeout per tick rather than one per row.
 */
@Component
public class SearchOutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(SearchOutboxRelay.class);

    /** Attempts after which every further failure is logged at WARN (outage, not a blip). */
    static final int WARN_AFTER_ATTEMPTS = 5;
    static final Duration BASE_BACKOFF = Duration.ofSeconds(1);
    static final Duration MAX_BACKOFF = Duration.ofMinutes(5);
    /** Upper bound on batches per tick so a large backlog can't monopolise the scheduler thread. */
    static final int MAX_BATCHES_PER_TICK = 20;

    private final SearchIndexOutboxRepository outboxRepository;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final TransactionTemplate transactionTemplate;
    private final String productTopic;
    private final String bundleTopic;
    private final boolean enabled;
    private final int batchSize;
    private final long sendTimeoutMs;
    private final int retentionDays;

    public SearchOutboxRelay(
            SearchIndexOutboxRepository outboxRepository,
            KafkaTemplate<String, Object> kafkaTemplate,
            TransactionTemplate transactionTemplate,
            @Value("${app.kafka.topics.product-events}") String productTopic,
            @Value("${app.kafka.topics.bundle-events}") String bundleTopic,
            @Value("${app.search.outbox.relay-enabled:true}") boolean enabled,
            @Value("${app.search.outbox.batch-size:200}") int batchSize,
            @Value("${app.search.outbox.send-timeout-ms:10000}") long sendTimeoutMs,
            @Value("${app.search.outbox.retention-days:7}") int retentionDays) {
        this.outboxRepository = outboxRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.transactionTemplate = transactionTemplate;
        this.productTopic = productTopic;
        this.bundleTopic = bundleTopic;
        this.enabled = enabled;
        this.batchSize = batchSize;
        this.sendTimeoutMs = sendTimeoutMs;
        this.retentionDays = retentionDays;
    }

    @Scheduled(fixedDelayString = "${app.search.outbox.relay-interval-ms:1000}")
    public void relay() {
        if (!enabled) return;
        for (int i = 0; i < MAX_BATCHES_PER_TICK; i++) {
            BatchResult result;
            try {
                result = transactionTemplate.execute(status -> relayBatch(Instant.now()));
            } catch (Exception e) {
                log.warn("[SEARCH OUTBOX] Relay batch failed: {}", e.getMessage());
                return;
            }
            // Stop when the backlog is drained or the broker is failing — the next tick retries.
            if (result == null || result.claimed() < batchSize || result.failed() > 0) return;
        }
    }

    @Scheduled(cron = "${app.search.outbox.cleanup-cron:0 30 3 * * *}")
    public void purgePublished() {
        if (!enabled) return;
        try {
            int deleted = outboxRepository.deletePublishedBefore(
                    Instant.now().minus(retentionDays, ChronoUnit.DAYS));
            if (deleted > 0) {
                log.info("[SEARCH OUTBOX] Purged {} published row(s) older than {} day(s)", deleted, retentionDays);
            }
        } catch (Exception e) {
            log.warn("[SEARCH OUTBOX] Purge failed: {}", e.getMessage());
        }
    }

    record BatchResult(int claimed, int published, int failed) {}

    /** Must run inside a transaction: the claim locks are held until the rows are updated. */
    BatchResult relayBatch(Instant now) {
        List<SearchIndexOutbox> rows = outboxRepository.claimDue(now, batchSize);
        if (rows.isEmpty()) return new BatchResult(0, 0, 0);

        Map<String, List<SearchIndexOutbox>> groups = new LinkedHashMap<>();
        for (SearchIndexOutbox row : rows) {
            groups.computeIfAbsent(row.getAggregateType() + ":" + row.getAggregateId(), k -> new ArrayList<>()).add(row);
        }

        // Fire every send first, then await — the broker round-trips overlap instead of queuing.
        List<PendingSend> pending = new ArrayList<>(groups.size());
        Exception firstFailure = null;
        for (List<SearchIndexOutbox> group : groups.values()) {
            if (firstFailure != null) {
                pending.add(new PendingSend(group, null));
                continue;
            }
            try {
                pending.add(new PendingSend(group, send(group)));
            } catch (Exception e) {
                firstFailure = e;
                pending.add(new PendingSend(group, null));
            }
        }

        List<UUID> publishedIds = new ArrayList<>();
        int failedGroups = 0;
        for (PendingSend p : pending) {
            Exception error = firstFailure;
            if (p.future() != null) {
                try {
                    p.future().get(sendTimeoutMs, TimeUnit.MILLISECONDS);
                    p.group().forEach(r -> publishedIds.add(r.getId()));
                    continue;
                } catch (Exception e) {
                    error = e;
                }
            }
            failedGroups++;
            backOff(p.group(), now, error);
        }

        if (!publishedIds.isEmpty()) {
            outboxRepository.markPublished(publishedIds, now);
        }
        if (failedGroups > 0) {
            log.warn("[SEARCH OUTBOX] {} of {} aggregate(s) not published; will retry with backoff: {}",
                    failedGroups, groups.size(), firstFailure != null ? firstFailure.getMessage() : "send failed");
        }
        return new BatchResult(rows.size(), groups.size() - failedGroups, failedGroups);
    }

    private CompletableFuture<?> send(List<SearchIndexOutbox> group) {
        SearchIndexOutbox latest = group.get(group.size() - 1);
        ChangeType changeType = coalesce(group);
        Instant occurredAt = latest.getCreatedAt();
        UUID id = latest.getAggregateId();
        if (SearchIndexOutbox.BUNDLE.equals(latest.getAggregateType())) {
            return kafkaTemplate.send(bundleTopic, id.toString(), new BundleChangedEvent(id, changeType, occurredAt));
        }
        UUID marketplaceId = group.stream().map(SearchIndexOutbox::getMarketplaceId)
                .filter(java.util.Objects::nonNull).reduce((a, b) -> b).orElse(null);
        return kafkaTemplate.send(productTopic, id.toString(),
                new ProductChangedEvent(id, marketplaceId, changeType, occurredAt));
    }

    /**
     * The newest row decides deletion; otherwise any content edit in the group outranks a
     * derived-field refresh, so consumers that only react to content edits still see it.
     */
    static ChangeType coalesce(List<SearchIndexOutbox> group) {
        if (SearchIndexOutbox.OP_DELETE.equals(group.get(group.size() - 1).getOperation())) {
            return ChangeType.DELETED;
        }
        boolean anyUpsert = group.stream().anyMatch(r -> SearchIndexOutbox.OP_UPSERT.equals(r.getOperation()));
        return anyUpsert ? ChangeType.UPDATED : ChangeType.REFRESHED;
    }

    private void backOff(List<SearchIndexOutbox> group, Instant now, Exception error) {
        String message = error != null ? error.getMessage() : "send failed";
        for (SearchIndexOutbox row : group) {
            int attempts = row.getAttempts() + 1;
            row.setAttempts(attempts);
            row.setNextAttemptAt(now.plus(backoffFor(attempts)));
            row.setLastError(message != null && message.length() > 500 ? message.substring(0, 500) : message);
            if (attempts == WARN_AFTER_ATTEMPTS) {
                log.warn("[SEARCH OUTBOX] {} {} has failed {} publish attempts — search may be stale until Kafka recovers",
                        row.getAggregateType(), row.getAggregateId(), attempts);
            }
        }
        outboxRepository.saveAll(group);
    }

    static Duration backoffFor(int attempts) {
        long seconds = BASE_BACKOFF.getSeconds() << Math.min(Math.max(attempts - 1, 0), 20);
        return seconds >= MAX_BACKOFF.getSeconds() ? MAX_BACKOFF : Duration.ofSeconds(seconds);
    }

    private record PendingSend(List<SearchIndexOutbox> group, CompletableFuture<?> future) {}
}
