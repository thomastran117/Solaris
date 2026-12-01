package backend.kafka.producers;

import backend.events.activity.BundleChangedEvent;
import backend.events.activity.ChangeType;
import backend.events.activity.ProductChangedEvent;
import backend.models.core.SearchIndexOutbox;
import backend.repositories.SearchIndexOutboxRepository;
import backend.testutil.TestIds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SearchOutboxRelayTest {

    private static final UUID PRODUCT_ID     = TestIds.uuid(1);
    private static final UUID OTHER_ID       = TestIds.uuid(2);
    private static final UUID BUNDLE_ID      = TestIds.uuid(3);
    private static final UUID MARKETPLACE_ID = TestIds.uuid(4);
    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

    private SearchIndexOutboxRepository repository;
    private KafkaTemplate<String, Object> kafkaTemplate;
    private SearchOutboxRelay relay;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        repository = mock(SearchIndexOutboxRepository.class);
        kafkaTemplate = mock(KafkaTemplate.class);
        relay = relay(true, 200);
    }

    private SearchOutboxRelay relay(boolean enabled, int batchSize) {
        return new SearchOutboxRelay(repository, kafkaTemplate,
                new TransactionTemplate(mock(PlatformTransactionManager.class)),
                "product-events", "bundle-events", enabled, batchSize, 1000, 7);
    }

    @Test
    void coalescesRowsPerAggregate_andPublishesOneKeyedMessageEach() {
        SearchIndexOutbox a1 = row(PRODUCT_ID, SearchIndexOutbox.OP_REFRESH, null);
        SearchIndexOutbox a2 = row(PRODUCT_ID, SearchIndexOutbox.OP_UPSERT, MARKETPLACE_ID);
        SearchIndexOutbox b1 = row(OTHER_ID, SearchIndexOutbox.OP_REFRESH, null);
        when(repository.claimDue(NOW, 200)).thenReturn(List.of(a1, a2, b1));
        sendsSucceed();

        SearchOutboxRelay.BatchResult result = relay.relayBatch(NOW);

        ArgumentCaptor<Object> payloads = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("product-events"), eq(PRODUCT_ID.toString()), payloads.capture());
        verify(kafkaTemplate).send(eq("product-events"), eq(OTHER_ID.toString()), payloads.capture());
        ProductChangedEvent first = (ProductChangedEvent) payloads.getAllValues().get(0);
        assertThat(first.changeType()).isEqualTo(ChangeType.UPDATED); // UPSERT outranks REFRESH
        assertThat(first.marketplaceId()).isEqualTo(MARKETPLACE_ID);
        assertThat(((ProductChangedEvent) payloads.getAllValues().get(1)).changeType()).isEqualTo(ChangeType.REFRESHED);

        assertThat(publishedIds()).containsExactlyInAnyOrder(a1.getId(), a2.getId(), b1.getId());
        assertThat(result).isEqualTo(new SearchOutboxRelay.BatchResult(3, 2, 0));
    }

    @Test
    void latestDelete_winsCoalescing() {
        assertThat(SearchOutboxRelay.coalesce(List.of(
                row(PRODUCT_ID, SearchIndexOutbox.OP_UPSERT, null),
                row(PRODUCT_ID, SearchIndexOutbox.OP_DELETE, null)))).isEqualTo(ChangeType.DELETED);
        assertThat(SearchOutboxRelay.coalesce(List.of(
                row(PRODUCT_ID, SearchIndexOutbox.OP_DELETE, null),
                row(PRODUCT_ID, SearchIndexOutbox.OP_REFRESH, null)))).isEqualTo(ChangeType.REFRESHED);
    }

    @Test
    void bundleRows_goToTheBundleTopic() {
        SearchIndexOutbox row = row(BUNDLE_ID, SearchIndexOutbox.OP_DELETE, null);
        row.setAggregateType(SearchIndexOutbox.BUNDLE);
        when(repository.claimDue(NOW, 200)).thenReturn(List.of(row));
        sendsSucceed();

        relay.relayBatch(NOW);

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq("bundle-events"), eq(BUNDLE_ID.toString()), payload.capture());
        assertThat(((BundleChangedEvent) payload.getValue()).changeType()).isEqualTo(ChangeType.DELETED);
    }

    @Test
    void failedAcknowledgement_backsOffInsteadOfMarkingPublished() {
        SearchIndexOutbox r = row(PRODUCT_ID, SearchIndexOutbox.OP_UPSERT, null);
        r.setAttempts(2);
        when(repository.claimDue(NOW, 200)).thenReturn(List.of(r));
        when(kafkaTemplate.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("broker down")));

        SearchOutboxRelay.BatchResult result = relay.relayBatch(NOW);

        verify(repository, never()).markPublished(any(), any());
        verify(repository).saveAll(List.of(r));
        assertThat(r.getAttempts()).isEqualTo(3);
        assertThat(r.getNextAttemptAt()).isEqualTo(NOW.plusSeconds(4));
        assertThat(r.getLastError()).contains("broker down");
        assertThat(result.failed()).isEqualTo(1);
    }

    @Test
    void sendThatThrows_skipsTheRestOfTheBatch_soAnOutageCostsOneTimeout() {
        when(repository.claimDue(NOW, 200)).thenReturn(List.of(
                row(PRODUCT_ID, SearchIndexOutbox.OP_UPSERT, null),
                row(OTHER_ID, SearchIndexOutbox.OP_UPSERT, null)));
        when(kafkaTemplate.send(anyString(), anyString(), any())).thenThrow(new RuntimeException("metadata timeout"));

        SearchOutboxRelay.BatchResult result = relay.relayBatch(NOW);

        verify(kafkaTemplate, times(1)).send(anyString(), anyString(), any());
        verify(repository, times(2)).saveAll(any());
        assertThat(result.failed()).isEqualTo(2);
    }

    @Test
    void backoff_isExponential_andCapped() {
        assertThat(SearchOutboxRelay.backoffFor(1)).isEqualTo(Duration.ofSeconds(1));
        assertThat(SearchOutboxRelay.backoffFor(4)).isEqualTo(Duration.ofSeconds(8));
        assertThat(SearchOutboxRelay.backoffFor(30)).isEqualTo(SearchOutboxRelay.MAX_BACKOFF);
    }

    @Test
    void emptyClaim_publishesNothing() {
        when(repository.claimDue(any(), anyInt())).thenReturn(List.of());

        assertThat(relay.relayBatch(NOW).claimed()).isZero();
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void relay_drainsFullBatchesUntilShort() {
        SearchOutboxRelay smallBatches = relay(true, 1);
        when(repository.claimDue(any(), eq(1)))
                .thenReturn(List.of(row(PRODUCT_ID, SearchIndexOutbox.OP_UPSERT, null)))
                .thenReturn(List.of());
        sendsSucceed();

        smallBatches.relay();

        verify(repository, times(2)).claimDue(any(), eq(1));
    }

    @Test
    void disabledRelay_doesNothing() {
        relay(false, 200).relay();
        relay(false, 200).purgePublished();
        verifyNoInteractions(repository, kafkaTemplate);
    }

    @Test
    void purgePublished_deletesRowsOlderThanRetention() {
        relay.purgePublished();
        verify(repository).deletePublishedBefore(any(Instant.class));
    }

    @SuppressWarnings("unchecked")
    private void sendsSucceed() {
        when(kafkaTemplate.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
    }

    @SuppressWarnings("unchecked")
    private Collection<UUID> publishedIds() {
        ArgumentCaptor<Collection<UUID>> ids = ArgumentCaptor.forClass(Collection.class);
        verify(repository).markPublished(ids.capture(), eq(NOW));
        return ids.getValue();
    }

    private static int seq = 100;

    private SearchIndexOutbox row(UUID aggregateId, String op, UUID marketplaceId) {
        SearchIndexOutbox r = SearchIndexOutbox.of(SearchIndexOutbox.PRODUCT, aggregateId, marketplaceId, op,
                NOW.minusSeconds(60).plusMillis(seq));
        r.setId(TestIds.uuid(seq++));
        return r;
    }
}
