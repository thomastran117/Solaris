package backend.services.impl.search;

import backend.dtos.responses.search.ReindexJobResponse;
import backend.exceptions.http.ConflictException;
import backend.exceptions.http.ResourceNotFoundException;
import backend.kafka.workers.IndexVersionManager;
import backend.kafka.workers.ProductIndexingService;
import backend.models.core.SearchIndexOutbox;
import backend.repositories.SearchIndexOutboxRepository;
import backend.services.intf.CacheService;
import backend.services.intf.search.SearchReindexService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/**
 * Rebuilds the {@code products} and {@code bundles} indexes from PostgreSQL without downtime.
 *
 * <p>Per alias: create the next versioned index → rebuild every document into it in id pages
 * (incremental writes are mirrored into it meanwhile) → atomically swap the alias → <b>replay</b>
 * every aggregate whose outbox row was written since the rebuild started, then drop the old index.
 * The replay closes the remaining gaps — a page built just before a concurrent edit, or an edit
 * handled by another instance that wasn't mirroring — because the sync re-reads PostgreSQL.
 * Rebuilding from the database (rather than copying the old index) means documents for deleted
 * rows never carry over.
 *
 * <p>Runs on a single background thread; a Redis lock keeps it to one job cluster-wide, and the
 * job status lives in Redis so any instance can report it.
 */
@Service
public class SearchReindexServiceImpl implements SearchReindexService {

    private static final Logger log = LoggerFactory.getLogger(SearchReindexServiceImpl.class);

    static final String LOCK_KEY = "search:reindex:lock";
    static final String JOB_KEY_PREFIX = "search:reindex:job:";
    static final long LOCK_TTL_SECONDS = 4 * 3600L;
    static final long JOB_TTL_SECONDS = 24 * 3600L;
    static final int REPLAY_CHUNK = 500;

    private final IndexVersionManager indexVersionManager;
    private final ProductIndexingService indexingService;
    private final SearchIndexOutboxRepository outboxRepository;
    private final CacheService cacheService;
    private final ObjectMapper objectMapper;
    private final ExecutorService executor;

    @Autowired // two constructors: this is the one Spring uses; the other injects a test executor
    public SearchReindexServiceImpl(IndexVersionManager indexVersionManager,
                                    ProductIndexingService indexingService,
                                    SearchIndexOutboxRepository outboxRepository,
                                    CacheService cacheService,
                                    ObjectMapper objectMapper) {
        this(indexVersionManager, indexingService, outboxRepository, cacheService, objectMapper,
                Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "search-reindex");
                    t.setDaemon(true);
                    return t;
                }));
    }

    SearchReindexServiceImpl(IndexVersionManager indexVersionManager, ProductIndexingService indexingService,
                             SearchIndexOutboxRepository outboxRepository, CacheService cacheService,
                             ObjectMapper objectMapper, ExecutorService executor) {
        this.indexVersionManager = indexVersionManager;
        this.indexingService = indexingService;
        this.outboxRepository = outboxRepository;
        this.cacheService = cacheService;
        this.objectMapper = objectMapper;
        this.executor = executor;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    @Override
    public ReindexJobResponse start() {
        UUID jobId = UUID.randomUUID();
        if (!cacheService.tryLock(LOCK_KEY, jobId.toString(), LOCK_TTL_SECONDS)) {
            throw new ConflictException("A search reindex is already running");
        }
        String mode = indexVersionManager.isEnabled() ? "ROLLOVER" : "INCREMENTAL";
        ReindexJobResponse job = new ReindexJobResponse(jobId, ReindexJobResponse.RUNNING, mode,
                Instant.now(), null, Map.of(), 0, 0, null);
        save(job);
        try {
            executor.submit(() -> run(job));
        } catch (RuntimeException e) {
            cacheService.unlock(LOCK_KEY, jobId.toString());
            throw e;
        }
        return job;
    }

    @Override
    public ReindexJobResponse status(UUID jobId) {
        String json = cacheService.get(JOB_KEY_PREFIX + jobId);
        if (json == null) throw new ResourceNotFoundException("Reindex job not found: " + jobId);
        try {
            return objectMapper.readValue(json, ReindexJobResponse.class);
        } catch (Exception e) {
            throw new IllegalStateException("Unreadable reindex job state", e);
        }
    }

    void run(ReindexJobResponse job) {
        Progress progress = new Progress();
        try {
            if (!indexVersionManager.isEnabled()) {
                // No versioned aliases to roll: re-queue every document into the live index.
                indexingService.reindexAll();
            } else {
                rebuild(ProductIndexingService.PRODUCTS_ALIAS, SearchIndexOutbox.PRODUCT, progress,
                        indexingService::forEachProductIdPage,
                        ids -> indexingService.buildProductDocuments(ids),
                        indexingService::syncProductsOrDefer);
                rebuild(ProductIndexingService.BUNDLES_ALIAS, SearchIndexOutbox.BUNDLE, progress,
                        indexingService::forEachBundleIdPage,
                        ids -> indexingService.buildBundleDocuments(ids),
                        indexingService::syncBundlesOrDefer);
            }
            save(progress.toJob(job, ReindexJobResponse.COMPLETED, null));
            log.info("[SEARCH REINDEX] Job {} completed: {} document(s), {} replayed, {} deferred to retry",
                    job.jobId(), progress.documents, progress.replayed, progress.deferred);
        } catch (Exception e) {
            log.error("[SEARCH REINDEX] Job {} failed: {}", job.jobId(), e.getMessage(), e);
            save(progress.toJob(job, ReindexJobResponse.FAILED, e.getMessage()));
        } finally {
            cacheService.unlock(LOCK_KEY, job.jobId().toString());
        }
    }

    private void rebuild(String alias, String aggregateType, Progress progress,
                         Consumer<Consumer<List<UUID>>> idPages,
                         Function<List<UUID>, List<?>> builder,
                         ToIntFunction<List<UUID>> syncOrDefer) {
        Instant startedAt = Instant.now();
        IndexVersionManager.Rollover rollover = indexVersionManager.beginRollover(alias);
        int[] written = {0};
        try {
            idPages.accept(ids -> {
                List<?> docs = builder.apply(ids);
                indexVersionManager.writeTo(rollover.newIndex(), docs);
                written[0] += docs.size();
            });
            indexVersionManager.completeRollover(rollover);
        } catch (IndexVersionManager.AliasSwappedException e) {
            // The new index is (or may be) serving: never delete it. Still converge it, then fail the job.
            progress.documents.put(alias, written[0]);
            replay(aggregateType, startedAt, progress, syncOrDefer);
            throw e;
        } catch (RuntimeException e) {
            // Pre-swap failure: the old index still serves, so the half-built one can go.
            indexVersionManager.abandonRollover(rollover);
            throw e;
        }
        progress.documents.put(alias, written[0]);
        replay(aggregateType, startedAt, progress, syncOrDefer);
    }

    /**
     * Converges anything that changed while the index was being rebuilt. Those outbox rows are
     * already published, so a chunk that fails is persisted for the retry scheduler instead of
     * being dropped, and the remaining chunks still run.
     */
    private void replay(String aggregateType, Instant since, Progress progress,
                        ToIntFunction<List<UUID>> syncOrDefer) {
        List<UUID> changed = outboxRepository.findAggregateIdsChangedSince(aggregateType, since);
        for (int i = 0; i < changed.size(); i += REPLAY_CHUNK) {
            progress.deferred += syncOrDefer.applyAsInt(changed.subList(i, Math.min(i + REPLAY_CHUNK, changed.size())));
        }
        progress.replayed += changed.size();
    }

    /** Counters accumulated across both aliases, so a failed job still reports what it did. */
    private static final class Progress {
        final Map<String, Integer> documents = new LinkedHashMap<>();
        int replayed;
        int deferred;

        ReindexJobResponse toJob(ReindexJobResponse job, String status, String error) {
            return new ReindexJobResponse(job.jobId(), status, job.mode(), job.startedAt(), Instant.now(),
                    documents, replayed, deferred, error);
        }
    }

    private void save(ReindexJobResponse job) {
        try {
            cacheService.set(JOB_KEY_PREFIX + job.jobId(), objectMapper.writeValueAsString(job), JOB_TTL_SECONDS);
        } catch (Exception e) {
            log.warn("[SEARCH REINDEX] Could not persist status of job {}: {}", job.jobId(), e.getMessage());
        }
    }
}
