package backend.models.core;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

/**
 * One Stripe event received on one endpoint. Written only through the queries in
 * {@code StripeWebhookEventRepository}; holds identifiers, never the payload.
 */
@Entity
@Getter
@NoArgsConstructor
@Table(name = "stripe_webhook_events")
public class StripeWebhookEvent {

    public static final String PROCESSING = "PROCESSING";
    public static final String DONE = "DONE";
    public static final String FAILED = "FAILED";

    @Id
    private UUID id;

    /** Stripe sends the same event id to every subscribed endpoint, and each must process it. */
    @Column(nullable = false, length = 20)
    private String endpoint;

    @Column(nullable = false)
    private String eventId;

    @Column(nullable = false, length = 100)
    private String eventType;

    @Column
    private String objectId;

    @Column
    private String paymentIntentId;

    /** Filled in when processing finishes, from the payment intent. */
    @Column
    private UUID orderId;

    @Column(nullable = false, length = 20)
    private String status;

    @Column(nullable = false)
    private int attempts;

    /** Identifies the delivery that holds the claim, so a slow one cannot undo a newer one. */
    @Column(nullable = false)
    private UUID claimToken;

    @Column(nullable = false)
    private Instant leaseExpiresAt;

    @Column(nullable = false)
    private Instant receivedAt;

    @Column
    private Instant finishedAt;
}
