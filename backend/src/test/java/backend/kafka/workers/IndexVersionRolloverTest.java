package backend.kafka.workers;

import backend.configurations.search.SearchIndexSettings;
import backend.documents.ProductDocument;
import backend.models.core.IndexVersion;
import backend.repositories.IndexVersionRepository;
import backend.testutil.TestIds;
import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.indices.UpdateAliasesRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.mapping.IndexCoordinates;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The rebuild-style rollover (#96): begin → mirror/write → complete or abandon. */
class IndexVersionRolloverTest {

    private ElasticsearchClient esClient;
    private IndexVersionRepository versionRepository;
    private ElasticsearchOperations operations;
    private IndexVersionManager manager;

    @BeforeEach
    void setUp() {
        esClient = mock(ElasticsearchClient.class, Mockito.RETURNS_DEEP_STUBS);
        versionRepository = mock(IndexVersionRepository.class);
        operations = mock(ElasticsearchOperations.class, Mockito.RETURNS_MOCKS);
        manager = new IndexVersionManager(esClient, versionRepository, mock(SearchIndexSettings.class), operations);
        ReflectionTestUtils.setField(manager, "enabled", true);

        IndexVersion current = new IndexVersion();
        current.setAlias("products");
        current.setVersion(3);
        current.setIndexName("products_v3");
        when(versionRepository.findById("products")).thenReturn(Optional.of(current));
    }

    @Test
    void beginRollover_createsNextVersion_andStartsMirroring() {
        IndexVersionManager.Rollover rollover = manager.beginRollover("products");

        assertThat(rollover).isEqualTo(new IndexVersionManager.Rollover("products", "products_v3", "products_v4", 4));
        List<ProductDocument> docs = List.of(new ProductDocument());
        manager.mirrorSave("products", docs);
        verify(operations).save(docs, IndexCoordinates.of("products_v4"));
    }

    @Test
    void secondRolloverOfTheSameAlias_isRejectedWhileOneIsPending() {
        manager.beginRollover("products");
        assertThatThrownBy(() -> manager.beginRollover("products")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void mirror_withoutPendingRollover_isANoOp() {
        manager.mirrorSave("products", List.of(new ProductDocument()));
        manager.mirrorDelete("products", Set.of(TestIds.uuid(1)));
        verifyNoInteractions(operations);
    }

    @Test
    void mirrorDelete_removesFromThePendingIndex() {
        manager.beginRollover("products");
        UUID id = TestIds.uuid(1);

        manager.mirrorDelete("products", Set.of(id));

        verify(operations).delete(id.toString(), IndexCoordinates.of("products_v4"));
    }

    @Test
    void mirrorFailure_isSwallowed_replayRepairsIt() {
        manager.beginRollover("products");
        when(operations.save(anyList(), any(IndexCoordinates.class))).thenThrow(new RuntimeException("busy"));

        manager.mirrorSave("products", List.of(new ProductDocument())); // must not throw
    }

    @Test
    void completeRollover_swapsAlias_recordsVersion_andStopsMirroring() throws Exception {
        IndexVersionManager.Rollover rollover = manager.beginRollover("products");

        manager.completeRollover(rollover);

        verify(esClient.indices()).updateAliases(any(co.elastic.clients.elasticsearch.indices.UpdateAliasesRequest.class));
        ArgumentCaptor<IndexVersion> saved = ArgumentCaptor.forClass(IndexVersion.class);
        verify(versionRepository).save(saved.capture());
        assertThat(saved.getValue().getIndexName()).isEqualTo("products_v4");
        assertThat(saved.getValue().getVersion()).isEqualTo(4);

        manager.mirrorSave("products", List.of(new ProductDocument()));
        verify(operations, never()).save(anyList(), any(IndexCoordinates.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void completeRollover_versionSaveFails_restoresTheOldAlias_soAbandonIsSafe() throws Exception {
        IndexVersionManager.Rollover rollover = manager.beginRollover("products");
        when(versionRepository.save(any())).thenThrow(new RuntimeException("db down"));

        assertThatThrownBy(() -> manager.completeRollover(rollover))
                .isInstanceOf(RuntimeException.class)
                .isNotInstanceOf(IndexVersionManager.AliasSwappedException.class);

        // Swapped forward, then back; the old index is never deleted.
        verify(esClient.indices(), Mockito.times(2)).updateAliases(any(UpdateAliasesRequest.class));
        verify(esClient.indices(), never()).delete(any(Function.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void completeRollover_versionSaveAndRestoreFail_reportsTheNewIndexAsLive() throws Exception {
        IndexVersionManager.Rollover rollover = manager.beginRollover("products");
        when(versionRepository.save(any())).thenThrow(new RuntimeException("db down"));
        when(esClient.indices().updateAliases(any(UpdateAliasesRequest.class)))
                .thenReturn(null)
                .thenThrow(new IOException("es down"));

        assertThatThrownBy(() -> manager.completeRollover(rollover))
                .isInstanceOf(IndexVersionManager.AliasSwappedException.class);
        verify(esClient.indices(), never()).delete(any(Function.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void completeRollover_swapErrorWithUnknownOutcome_isNeverAbandonable() throws Exception {
        IndexVersionManager.Rollover rollover = manager.beginRollover("products");
        when(esClient.indices().updateAliases(any(UpdateAliasesRequest.class))).thenThrow(new IOException("timeout"));
        when(esClient.indices().getAlias(any(Function.class))).thenThrow(new IOException("still down"));

        assertThatThrownBy(() -> manager.completeRollover(rollover))
                .isInstanceOf(IndexVersionManager.AliasSwappedException.class);
        verify(versionRepository, never()).save(any());
    }

    @Test
    void abandonRollover_stopsMirroring_andNeverTouchesTheAlias() throws Exception {
        IndexVersionManager.Rollover rollover = manager.beginRollover("products");

        manager.abandonRollover(rollover);

        verify(versionRepository, never()).save(any());
        manager.mirrorSave("products", List.of(new ProductDocument()));
        verify(operations, never()).save(anyList(), any(IndexCoordinates.class));
        // A new rollover may start again afterwards.
        manager.beginRollover("products");
    }

    @Test
    void beginRollover_whenDisabled_isRejected() {
        ReflectionTestUtils.setField(manager, "enabled", false);
        assertThatThrownBy(() -> manager.beginRollover("products")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void writeTo_emptyList_skipsTheCall() {
        manager.writeTo("products_v4", List.of());
        verifyNoInteractions(operations);
    }
}
