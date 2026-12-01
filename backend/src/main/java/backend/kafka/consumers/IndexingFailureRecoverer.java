package backend.kafka.consumers;

import backend.models.core.IndexingFailure;
import backend.repositories.IndexingFailureRepository;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;

import java.util.UUID;

/**
 * Final step for an indexing record whose Elasticsearch write kept failing after the container's
 * retries: records it in {@code indexing_failures}, where {@code IndexingRetryScheduler} retries it
 * with bounded attempts and operators can list and re-drive it through the admin API.
 *
 * <p>A record that does not even name an aggregate (no usable key or payload) cannot be retried
 * from the table, so it goes to the dead-letter topic instead.
 */
public class IndexingFailureRecoverer implements ConsumerRecordRecoverer {

    private static final Logger log = LoggerFactory.getLogger(IndexingFailureRecoverer.class);

    private final IndexingFailureRepository failureRepository;
    private final String bundleTopic;
    private final ConsumerRecordRecoverer deadLetter;

    public IndexingFailureRecoverer(IndexingFailureRepository failureRepository, String bundleTopic,
                                    ConsumerRecordRecoverer deadLetter) {
        this.failureRepository = failureRepository;
        this.bundleTopic = bundleTopic;
        this.deadLetter = deadLetter;
    }

    @Override
    public void accept(ConsumerRecord<?, ?> record, Exception exception) {
        UUID id = ProductIndexingKafkaConsumer.aggregateId(castKey(record));
        if (id == null) {
            log.warn("[SEARCH INDEX] Unidentifiable record sent to DLQ: topic={} offset={}", record.topic(), record.offset());
            deadLetter.accept(record, exception);
            return;
        }
        IndexingFailure failure = new IndexingFailure();
        failure.setDocumentType(bundleTopic.equals(record.topic()) ? "BUNDLE" : "PRODUCT");
        failure.setDocumentId(id);
        failure.setOperation("INDEX"); // state-based: INDEX re-reads the row and removes it if gone
        String message = exception != null ? exception.getMessage() : null;
        failure.setErrorMessage(message != null && message.length() > 500 ? message.substring(0, 500) : message);
        failureRepository.save(failure);
        log.warn("[SEARCH INDEX] {} {} recorded for retry after repeated failures: {}",
                failure.getDocumentType(), id, message);
    }

    @SuppressWarnings("unchecked")
    private static ConsumerRecord<String, ?> castKey(ConsumerRecord<?, ?> record) {
        return record.key() == null || record.key() instanceof String
                ? (ConsumerRecord<String, ?>) record
                : new ConsumerRecord<>(record.topic(), record.partition(), record.offset(),
                        String.valueOf(record.key()), record.value());
    }
}
