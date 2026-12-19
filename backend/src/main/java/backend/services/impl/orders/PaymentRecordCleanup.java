package backend.services.impl.orders;

import backend.repositories.GuestOrderTokenRepository;
import backend.repositories.OrderRequestRepository;
import backend.repositories.StripeWebhookEventRepository;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/** Deletes idempotency records and guest order tokens that can no longer matter. */
@Component
public class PaymentRecordCleanup {

    static final Duration ORDER_REQUEST_RETENTION = Duration.ofDays(30);
    /** Kept past Stripe's retries and the usual dispute window, as the trail of an order's payment. */
    static final Duration WEBHOOK_EVENT_RETENTION = Duration.ofDays(180);

    private final OrderRequestRepository orderRequestRepository;
    private final StripeWebhookEventRepository webhookEventRepository;
    private final GuestOrderTokenRepository guestTokenRepository;

    public PaymentRecordCleanup(OrderRequestRepository orderRequestRepository,
                                StripeWebhookEventRepository webhookEventRepository,
                                GuestOrderTokenRepository guestTokenRepository) {
        this.orderRequestRepository = orderRequestRepository;
        this.webhookEventRepository = webhookEventRepository;
        this.guestTokenRepository = guestTokenRepository;
    }

    @Scheduled(cron = "0 40 3 * * *")
    public void purge() {
        Instant now = Instant.now();
        orderRequestRepository.deleteCreatedBefore(now.minus(ORDER_REQUEST_RETENTION));
        webhookEventRepository.deleteReceivedBefore(now.minus(WEBHOOK_EVENT_RETENTION));
        guestTokenRepository.deleteExpiredBefore(now);
    }
}
