package backend.kafka.consumers;

import backend.events.activity.BundleChangedEvent;
import backend.events.activity.ChangeType;
import backend.events.activity.ProductChangedEvent;
import backend.kafka.workers.ProductIndexingService;
import backend.testutil.TestIds;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class ProductIndexingKafkaConsumerTest {

    private static final UUID PRODUCT_ID = TestIds.uuid(1);
    private static final UUID OTHER_ID   = TestIds.uuid(2);
    private static final UUID BUNDLE_ID  = TestIds.uuid(3);

    private ProductIndexingService indexingService;
    private ProductIndexingKafkaConsumer consumer;

    @BeforeEach
    void setUp() {
        indexingService = mock(ProductIndexingService.class);
        consumer = new ProductIndexingKafkaConsumer(indexingService);
    }

    @Test
    void productBatch_syncsEveryDistinctProduct_regardlessOfChangeType() {
        consumer.onProductEvents(List.of(
                productRecord(PRODUCT_ID, ChangeType.UPDATED),
                productRecord(OTHER_ID, ChangeType.DELETED),
                productRecord(PRODUCT_ID, ChangeType.REFRESHED)));

        assertThat(syncedProducts()).containsExactly(PRODUCT_ID, OTHER_ID);
    }

    @Test
    void productRecord_withUndeserializablePayload_isStillSyncedByKey() {
        // ErrorHandlingDeserializer delivers a null value when the payload can't be parsed.
        consumer.onProductEvents(List.of(new ConsumerRecord<>("product-events", 0, 7L, PRODUCT_ID.toString(), null)));

        assertThat(syncedProducts()).containsExactly(PRODUCT_ID);
    }

    @Test
    void productRecord_withoutKey_fallsBackToPayloadId() {
        Object payload = new ProductChangedEvent(PRODUCT_ID, null, ChangeType.UPDATED, Instant.now());
        consumer.onProductEvents(List.of(new ConsumerRecord<>("product-events", 0, 1L, null, payload)));

        assertThat(syncedProducts()).containsExactly(PRODUCT_ID);
    }

    @Test
    void recordWithNoUsableId_isSkipped() {
        consumer.onProductEvents(List.of(
                new ConsumerRecord<>("product-events", 0, 1L, "not-a-uuid", null),
                productRecord(PRODUCT_ID, ChangeType.UPDATED)));

        assertThat(syncedProducts()).containsExactly(PRODUCT_ID);
    }

    @Test
    void elasticsearchFailure_propagatesToTheContainerErrorHandler() {
        doThrow(new RuntimeException("ES down")).when(indexingService).syncProducts(any());

        assertThatThrownBy(() -> consumer.onProductEvents(List.of(productRecord(PRODUCT_ID, ChangeType.UPDATED))))
                .hasMessage("ES down");
    }

    @Test
    void bundleBatch_syncsBundles() {
        Object payload = new BundleChangedEvent(BUNDLE_ID, ChangeType.DELETED, Instant.now());
        consumer.onBundleEvents(List.of(new ConsumerRecord<>("bundle-events", 0, 1L, BUNDLE_ID.toString(), payload)));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<UUID>> ids = ArgumentCaptor.forClass(Collection.class);
        verify(indexingService).syncBundles(ids.capture());
        assertThat(ids.getValue()).containsExactly(BUNDLE_ID);
    }

    private ConsumerRecord<String, Object> productRecord(UUID id, ChangeType type) {
        return new ConsumerRecord<>("product-events", 0, 0L, id.toString(),
                new ProductChangedEvent(id, null, type, Instant.now()));
    }

    @SuppressWarnings("unchecked")
    private Collection<UUID> syncedProducts() {
        ArgumentCaptor<Collection<UUID>> ids = ArgumentCaptor.forClass(Collection.class);
        verify(indexingService).syncProducts(ids.capture());
        return ids.getValue();
    }
}
