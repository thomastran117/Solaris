package backend.kafka.consumers;

import backend.events.email.EmailEvent;
import backend.kafka.workers.EmailSender;
import backend.services.intf.CacheService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

@Component
public class EmailKafkaConsumer {

    private static final Logger log = LoggerFactory.getLogger(EmailKafkaConsumer.class);
    private static final long DEDUP_TTL_SECONDS = 86_400L; // 24 h
    /** Outbox-relayed emails can be republished after a rollback; remember them longer. */
    private static final long DELIVERY_KEY_TTL_SECONDS = 7 * 86_400L;
    private static final String CLAIMED = "1";

    private final EmailSender sender;
    private final CacheService cacheService;

    public EmailKafkaConsumer(EmailSender sender, CacheService cacheService) {
        this.sender = sender;
        this.cacheService = cacheService;
    }

    @KafkaListener(topics = "${app.kafka.topics.email-events}", groupId = "email-worker",
                   containerFactory = "emailKafkaListenerContainerFactory")
    public void onEmailEvent(EmailEvent event,
                             @Header(KafkaHeaders.RECEIVED_TOPIC) String topic,
                             @Header(KafkaHeaders.RECEIVED_PARTITION) int partition,
                             @Header(KafkaHeaders.OFFSET) long offset) {
        // Dedup: skip an email that was already sent. An event with a delivery key is identified by
        // it, so the same email published twice (a new offset) is caught too; otherwise by offset,
        // which covers redelivery after a crash-before-commit rebalance. tryLock is a Redis SET NX.
        String deliveryKey = event.deliveryKey();
        String dedupKey = deliveryKey != null
                ? "email:dedup:" + deliveryKey
                : "email:dedup:" + topic + ":" + partition + ":" + offset;
        boolean claimed = false;
        try {
            if (!cacheService.tryLock(dedupKey, CLAIMED,
                    deliveryKey != null ? DELIVERY_KEY_TTL_SECONDS : DEDUP_TTL_SECONDS)) {
                log.info("[EMAIL] Skipping duplicate delivery t={} p={} o={}", topic, partition, offset);
                return;
            }
            claimed = true;
        } catch (Exception e) {
            // Redis unavailable — proceed without dedup rather than blocking email delivery.
            log.warn("[EMAIL] Dedup check failed, proceeding without dedup: {}", e.getMessage());
        }
        try {
            sender.send(event);
        } catch (RuntimeException e) {
            // Let the listener's retry send it: a claim left behind would make the retry skip it.
            if (claimed) release(dedupKey);
            throw e;
        }
    }

    private void release(String dedupKey) {
        try {
            cacheService.unlock(dedupKey, CLAIMED);
        } catch (Exception e) {
            log.warn("[EMAIL] Could not release {} after a failed send: {}", dedupKey, e.getMessage());
        }
    }
}
