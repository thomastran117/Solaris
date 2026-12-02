package backend.services.impl.search;

import backend.documents.BundleDocument;
import backend.documents.ProductDocument;
import backend.dtos.responses.search.ReindexJobResponse;
import backend.exceptions.http.ConflictException;
import backend.exceptions.http.ResourceNotFoundException;
import backend.kafka.workers.IndexVersionManager;
import backend.kafka.workers.ProductIndexingService;
import backend.models.core.SearchIndexOutbox;
import backend.repositories.SearchIndexOutboxRepository;
import backend.services.intf.CacheService;
import backend.testutil.TestIds;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SearchReindexServiceImplTest {

    private static final UUID P1 = TestIds.uuid(1);
    private static final UUID P2 = TestIds.uuid(2);
    private static final UUID B1 = TestIds.uuid(3);

    private IndexVersionManager versionManager;
    private ProductIndexingService indexingService;
    private SearchIndexOutboxRepository outboxRepository;
    private CacheService cacheService;
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private SearchReindexServiceImpl service;

    private final IndexVersionManager.Rollover products =
            new IndexVersionManager.Rollover("products", "products_v1", "products_v2", 2);
    private final IndexVersionManager.Rollover bundles =
            new IndexVersionManager.Rollover("bundles", "bundles_v1", "bundles_v2", 2);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        versionManager = mock(IndexVersionManager.class);
        indexingService = mock(ProductIndexingService.class);
        outboxRepository = mock(SearchIndexOutboxRepository.class);
        cacheService = mock(CacheService.class);
        service = new SearchReindexServiceImpl(versionManager, indexingService, outboxRepository,
                cacheService, objectMapper, new DirectExecutor());

        when(cacheService.tryLock(eq(SearchReindexServiceImpl.LOCK_KEY), anyString(), anyLong())).thenReturn(true);
        when(versionManager.isEnabled()).thenReturn(true);
        when(versionManager.beginRollover("products")).thenReturn(products);
        when(versionManager.beginRollover("bundles")).thenReturn(bundles);
        doAnswer(inv -> { ((Consumer<List<UUID>>) inv.getArgument(0)).accept(List.of(P1, P2)); return null; })
                .when(indexingService).forEachProductIdPage(any());
        doAnswer(inv -> { ((Consumer<List<UUID>>) inv.getArgument(0)).accept(List.of(B1)); return null; })
                .when(indexingService).forEachBundleIdPage(any());
        when(indexingService.buildProductDocuments(List.of(P1, P2)))
                .thenReturn(List.of(new ProductDocument(), new ProductDocument()));
        when(indexingService.buildBundleDocuments(List.of(B1))).thenReturn(List.of(new BundleDocument()));
        when(outboxRepository.findAggregateIdsChangedSince(anyString(), any())).thenReturn(List.of());
    }

    @Test
    void start_rebuildsFromPostgres_swapsAlias_thenReplaysChangesMadeDuringTheRebuild() throws Exception {
        when(outboxRepository.findAggregateIdsChangedSince(eq(SearchIndexOutbox.PRODUCT), any(Instant.class)))
                .thenReturn(List.of(P2));

        ReindexJobResponse started = service.start();

        InOrder order = inOrder(versionManager, indexingService, outboxRepository);
        order.verify(versionManager).beginRollover("products");
        order.verify(versionManager).writeTo(eq("products_v2"), any());
        order.verify(versionManager).completeRollover(products);
        order.verify(outboxRepository).findAggregateIdsChangedSince(eq(SearchIndexOutbox.PRODUCT), any());
        order.verify(indexingService).syncProductsOrDefer(List.of(P2));
        order.verify(versionManager).completeRollover(bundles);

        ReindexJobResponse done = lastSavedJob();
        assertThat(done.jobId()).isEqualTo(started.jobId());
        assertThat(done.status()).isEqualTo(ReindexJobResponse.COMPLETED);
        assertThat(done.mode()).isEqualTo("ROLLOVER");
        assertThat(done.documents()).isEqualTo(Map.of("products", 2, "bundles", 1));
        assertThat(done.replayed()).isEqualTo(1);
        verify(cacheService).unlock(SearchReindexServiceImpl.LOCK_KEY, started.jobId().toString());
    }

    @Test
    void rebuildFailure_abandonsTheNewIndex_keepsTheOldAlias_andMarksFailed() throws Exception {
        doThrow(new RuntimeException("bulk rejected")).when(versionManager).writeTo(eq("products_v2"), any());

        ReindexJobResponse started = service.start();

        verify(versionManager).abandonRollover(products);
        verify(versionManager, never()).completeRollover(any());
        ReindexJobResponse failed = lastSavedJob();
        assertThat(failed.status()).isEqualTo(ReindexJobResponse.FAILED);
        assertThat(failed.error()).isEqualTo("bulk rejected");
        verify(cacheService).unlock(SearchReindexServiceImpl.LOCK_KEY, started.jobId().toString());
    }

    @Test
    void failureAfterTheAliasSwapped_keepsTheLiveIndex_stillReplays_andMarksFailed() throws Exception {
        doThrow(new IndexVersionManager.AliasSwappedException("version row not saved", new RuntimeException()))
                .when(versionManager).completeRollover(products);
        when(outboxRepository.findAggregateIdsChangedSince(eq(SearchIndexOutbox.PRODUCT), any(Instant.class)))
                .thenReturn(List.of(P1));

        service.start();

        verify(versionManager, never()).abandonRollover(any());
        verify(indexingService).syncProductsOrDefer(List.of(P1));
        verify(versionManager, never()).beginRollover("bundles");
        ReindexJobResponse failed = lastSavedJob();
        assertThat(failed.status()).isEqualTo(ReindexJobResponse.FAILED);
        assertThat(failed.documents()).isEqualTo(Map.of("products", 2));
        assertThat(failed.replayed()).isEqualTo(1);
    }

    @Test
    void preSwapCompleteFailure_abandonsTheNewIndex() throws Exception {
        doThrow(new RuntimeException("alias swap failed")).when(versionManager).completeRollover(products);

        service.start();

        verify(versionManager).abandonRollover(products);
        assertThat(lastSavedJob().status()).isEqualTo(ReindexJobResponse.FAILED);
    }

    @Test
    void replayFailures_areDeferredToRetry_andTheJobStillCompletes() throws Exception {
        when(outboxRepository.findAggregateIdsChangedSince(eq(SearchIndexOutbox.PRODUCT), any(Instant.class)))
                .thenReturn(List.of(P1, P2));
        when(indexingService.syncProductsOrDefer(List.of(P1, P2))).thenReturn(2);

        service.start();

        verify(versionManager).completeRollover(bundles);
        ReindexJobResponse done = lastSavedJob();
        assertThat(done.status()).isEqualTo(ReindexJobResponse.COMPLETED);
        assertThat(done.replayed()).isEqualTo(2);
        assertThat(done.deferred()).isEqualTo(2);
    }

    @Test
    void versioningDisabled_requeuesIntoTheLiveIndex() throws Exception {
        when(versionManager.isEnabled()).thenReturn(false);

        service.start();

        verify(indexingService).reindexAll();
        verify(versionManager, never()).beginRollover(anyString());
        ReindexJobResponse done = lastSavedJob();
        assertThat(done.mode()).isEqualTo("INCREMENTAL");
        assertThat(done.status()).isEqualTo(ReindexJobResponse.COMPLETED);
    }

    @Test
    void start_whileAnotherJobHoldsTheLock_isRejected() {
        when(cacheService.tryLock(eq(SearchReindexServiceImpl.LOCK_KEY), anyString(), anyLong())).thenReturn(false);

        assertThatThrownBy(() -> service.start()).isInstanceOf(ConflictException.class);
        verify(versionManager, never()).beginRollover(anyString());
    }

    @Test
    void status_readsJobFromCache_orThrowsNotFound() throws Exception {
        UUID jobId = TestIds.uuid(9);
        ReindexJobResponse job = new ReindexJobResponse(jobId, ReindexJobResponse.RUNNING, "ROLLOVER",
                Instant.parse("2026-12-01T00:00:00Z"), null, Map.of(), 0, 0, null);
        when(cacheService.get(SearchReindexServiceImpl.JOB_KEY_PREFIX + jobId))
                .thenReturn(objectMapper.writeValueAsString(job));

        assertThat(service.status(jobId)).isEqualTo(job);
        assertThatThrownBy(() -> service.status(TestIds.uuid(10))).isInstanceOf(ResourceNotFoundException.class);
    }

    private ReindexJobResponse lastSavedJob() throws Exception {
        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(cacheService, org.mockito.Mockito.atLeastOnce())
                .set(anyString(), json.capture(), eq(SearchReindexServiceImpl.JOB_TTL_SECONDS));
        List<String> all = json.getAllValues();
        return objectMapper.readValue(all.get(all.size() - 1), ReindexJobResponse.class);
    }

    /** Runs submitted work inline so the job completes inside start(). */
    private static final class DirectExecutor extends AbstractExecutorService {
        @Override public void execute(Runnable command) { command.run(); }
        @Override public void shutdown() {}
        @Override public List<Runnable> shutdownNow() { return List.of(); }
        @Override public boolean isShutdown() { return false; }
        @Override public boolean isTerminated() { return false; }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return true; }
    }
}
