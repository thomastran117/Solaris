package backend.kafka.consumers;

import backend.services.impl.seo.StorefrontRevalidationClient;
import backend.testutil.TestIds;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StorefrontRevalidationConsumerTest {

    private static final UUID A = TestIds.uuid(1);
    private static final UUID B = TestIds.uuid(2);

    @Test
    @SuppressWarnings("unchecked")
    void batchBecomesOneRequestWithDistinctProductTags() throws Exception {
        StorefrontRevalidationClient client = mock(StorefrontRevalidationClient.class);
        when(client.isEnabled()).thenReturn(true);

        new StorefrontRevalidationConsumer(client).onProductEvents(List.of(
                new ConsumerRecord<>("product-events", 0, 1L, A.toString(), null),
                new ConsumerRecord<>("product-events", 0, 2L, B.toString(), null),
                new ConsumerRecord<>("product-events", 0, 3L, A.toString(), null),
                new ConsumerRecord<>("product-events", 0, 4L, "garbage", null)));

        ArgumentCaptor<Collection<String>> tags = ArgumentCaptor.forClass(Collection.class);
        verify(client).revalidate(tags.capture());
        assertThat(tags.getValue()).containsExactly("product:" + A, "product:" + B);
    }

    @Test
    void disabledClient_skipsTheWork() throws Exception {
        StorefrontRevalidationClient client = mock(StorefrontRevalidationClient.class);

        new StorefrontRevalidationConsumer(client).onProductEvents(
                List.of(new ConsumerRecord<>("product-events", 0, 1L, A.toString(), null)));

        verify(client, never()).revalidate(any());
    }
}
