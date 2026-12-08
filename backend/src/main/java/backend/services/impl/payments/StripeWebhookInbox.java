package backend.services.impl.payments;

import backend.exceptions.http.ConflictException;
import backend.models.core.StripeWebhookEvent;
import backend.repositories.StripeWebhookEventRepository;
import backend.services.intf.payments.PaymentService.WebhookEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Runs the handler of a Stripe event once per endpoint. An event is acknowledged only after its
 * handler succeeded; on any other outcome Stripe is told to send it again. After a crash the lease
 * runs out and the next delivery takes over, so handlers must tolerate a repeat.
 */
@Service
public class StripeWebhookInbox {

    public static final String ORDERS = "ORDERS";
    public static final String PREMIUM = "PREMIUM";

    /** Longer than a handler takes, far shorter than Stripe's days of retries. */
    static final Duration LEASE = Duration.ofMinutes(5);

    private static final Logger log = LoggerFactory.getLogger(StripeWebhookInbox.class);

    private final StripeWebhookEventRepository repository;

    public StripeWebhookInbox(StripeWebhookEventRepository repository) {
        this.repository = repository;
    }

    /** @throws ConflictException when another delivery of the event is still being processed */
    public void process(String endpoint, WebhookEvent event, Runnable handler) {
        UUID token = UUID.randomUUID();
        Instant now = Instant.now();
        int claimed = repository.claim(token, endpoint, event.eventId(), event.type(), event.objectId(),
                paymentIntentId(event), now.plus(LEASE), now);
        if (claimed == 0) {
            if (repository.findStatus(endpoint, event.eventId()).filter(StripeWebhookEvent.DONE::equals).isPresent()) {
                return;
            }
            throw new ConflictException("This event is already being processed");
        }

        try {
            handler.run();
        } catch (RuntimeException e) {
            log.warn("[WEBHOOK] Event {} ({}) failed and will be retried by Stripe: {}",
                    event.eventId(), event.type(), e.toString());
            release(token);
            throw e;
        }
        repository.markDone(endpoint, event.eventId(), Instant.now());
    }

    /** Best effort: if this fails too, the lease runs out and a later retry is accepted. */
    private void release(UUID token) {
        try {
            repository.markFailed(token);
        } catch (RuntimeException e) {
            log.warn("[WEBHOOK] Could not release claim {}: {}", token, e.toString());
        }
    }

    private static String paymentIntentId(WebhookEvent event) {
        if (event.type().startsWith("payment_intent.")) return event.objectId();
        String id = event.metadata().get("paymentIntentId");
        return id == null || id.isBlank() ? null : id;
    }
}
