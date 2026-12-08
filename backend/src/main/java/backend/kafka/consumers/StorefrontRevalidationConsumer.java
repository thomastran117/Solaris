package backend.kafka.consumers;

import backend.services.impl.seo.StorefrontRevalidationClient;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Keeps server-rendered product pages fresh: every product change on {@code product-events}
 * (edits, stock, deletion, hiding) revalidates the {@code product:<id>} cache tag on the Next.js
 * storefront. Batched, so a burst of stock movements becomes one request. Its own consumer group,
 * so it never delays search indexing.
 *
 * <p>Failures are retried by the container; after that the batch is dropped with a log line —
 * the storefront's 60 s ISR window guarantees convergence, so nothing is dead-lettered.
 */
@Component
public class StorefrontRevalidationConsumer {

    private final StorefrontRevalidationClient client;

    public StorefrontRevalidationConsumer(StorefrontRevalidationClient client) {
        this.client = client;
    }

    @KafkaListener(topics = "${app.kafka.topics.product-events}", groupId = "storefront-revalidator",
                   containerFactory = "storefrontRevalidationKafkaListenerContainerFactory")
    public void onProductEvents(List<ConsumerRecord<String, Object>> records) throws Exception {
        if (!client.isEnabled()) return;
        Set<String> tags = new LinkedHashSet<>();
        for (ConsumerRecord<String, Object> record : records) {
            UUID id = ProductIndexingKafkaConsumer.aggregateId(record);
            if (id != null) tags.add("product:" + id);
        }
        client.revalidate(tags);
    }
}
