package backend.kafka.consumers;

import backend.events.activity.BundleChangedEvent;
import backend.events.activity.ProductChangedEvent;
import backend.kafka.workers.ProductIndexingService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Keeps the Elasticsearch projection in step with PostgreSQL.
 *
 * <p>Batch listener, and <b>state-based</b> rather than event-based: every record only names an
 * aggregate (the record key), and the batch is resolved by re-reading the current rows —
 * existing ones are (re)indexed, missing ones are removed. That makes redelivery, duplicates and
 * out-of-order delivery harmless, and lets a record whose payload failed to deserialize still be
 * processed from its key.
 *
 * <p>The write is synchronous: the offsets are committed only after Elasticsearch accepted the
 * batch. A failure is thrown back to the container's error handler, which retries the batch and
 * then hands each record to {@code IndexingFailureRecoverer} ({@code indexing_failures} table).
 */
@Component
public class ProductIndexingKafkaConsumer {

    private static final Logger log = LoggerFactory.getLogger(ProductIndexingKafkaConsumer.class);

    private final ProductIndexingService indexingService;

    public ProductIndexingKafkaConsumer(ProductIndexingService indexingService) {
        this.indexingService = indexingService;
    }

    @KafkaListener(topics = "${app.kafka.topics.product-events}", groupId = "indexer",
                   containerFactory = "indexerKafkaListenerContainerFactory")
    public void onProductEvents(List<ConsumerRecord<String, Object>> records) {
        indexingService.syncProducts(aggregateIds(records));
    }

    @KafkaListener(topics = "${app.kafka.topics.bundle-events}", groupId = "indexer",
                   containerFactory = "indexerKafkaListenerContainerFactory")
    public void onBundleEvents(List<ConsumerRecord<String, Object>> records) {
        indexingService.syncBundles(aggregateIds(records));
    }

    static Set<UUID> aggregateIds(List<ConsumerRecord<String, Object>> records) {
        Set<UUID> ids = new LinkedHashSet<>();
        for (ConsumerRecord<String, Object> record : records) {
            UUID id = aggregateId(record);
            if (id != null) {
                ids.add(id);
            } else {
                log.warn("[SEARCH INDEX] Skipping record without a usable aggregate id: topic={} partition={} offset={}",
                        record.topic(), record.partition(), record.offset());
            }
        }
        return ids;
    }

    /** The record key is the aggregate id; the payload is only a fallback (e.g. a keyless record). */
    static UUID aggregateId(ConsumerRecord<String, ?> record) {
        if (record.key() != null) {
            try {
                return UUID.fromString(record.key());
            } catch (IllegalArgumentException ignored) {
                // fall through to the payload
            }
        }
        Object value = record.value();
        if (value instanceof ProductChangedEvent e) return e.productId();
        if (value instanceof BundleChangedEvent e) return e.bundleId();
        return null;
    }
}
