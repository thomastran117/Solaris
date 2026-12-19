package backend.repositories;

import backend.models.core.StripeWebhookEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface StripeWebhookEventRepository extends JpaRepository<StripeWebhookEvent, UUID> {

    /**
     * Claims an event that is new, that failed, or whose previous delivery died and let its lease
     * run out.
     *
     * @return 1 when the caller may process it; 0 when it is done or still being processed
     */
    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO stripe_webhook_events
                (id, endpoint, event_id, event_type, object_id, payment_intent_id, status, attempts,
                 claim_token, lease_expires_at, received_at)
            VALUES (:token, :endpoint, :eventId, :eventType, CAST(:objectId AS varchar),
                    CAST(:paymentIntentId AS varchar), 'PROCESSING', 1,
                    :token, :leaseExpiresAt, :now)
            ON CONFLICT (endpoint, event_id) DO UPDATE
                SET status = 'PROCESSING',
                    attempts = stripe_webhook_events.attempts + 1,
                    claim_token = excluded.claim_token,
                    lease_expires_at = excluded.lease_expires_at
                WHERE stripe_webhook_events.status = 'FAILED'
                   OR (stripe_webhook_events.status = 'PROCESSING'
                       AND stripe_webhook_events.lease_expires_at <= :now)
            """, nativeQuery = true)
    int claim(@Param("token") UUID token, @Param("endpoint") String endpoint, @Param("eventId") String eventId,
              @Param("eventType") String eventType, @Param("objectId") String objectId,
              @Param("paymentIntentId") String paymentIntentId,
              @Param("leaseExpiresAt") Instant leaseExpiresAt, @Param("now") Instant now);

    @Query("SELECT e.status FROM StripeWebhookEvent e WHERE e.endpoint = :endpoint AND e.eventId = :eventId")
    Optional<String> findStatus(@Param("endpoint") String endpoint, @Param("eventId") String eventId);

    /** Not limited to the claim holder: whoever finished the work, it is done. */
    @Transactional
    @Modifying
    @Query(value = """
            UPDATE stripe_webhook_events
            SET status = 'DONE', finished_at = :now,
                order_id = (SELECT o.id FROM orders o
                            WHERE o.payment_intent_id = stripe_webhook_events.payment_intent_id
                            LIMIT 1)
            WHERE endpoint = :endpoint AND event_id = :eventId
            """, nativeQuery = true)
    int markDone(@Param("endpoint") String endpoint, @Param("eventId") String eventId, @Param("now") Instant now);

    @Transactional
    @Modifying
    @Query("UPDATE StripeWebhookEvent e SET e.status = 'FAILED' WHERE e.claimToken = :token AND e.status = 'PROCESSING'")
    int markFailed(@Param("token") UUID token);

    @Transactional
    @Modifying
    @Query("DELETE FROM StripeWebhookEvent e WHERE e.receivedAt < :cutoff")
    int deleteReceivedBefore(@Param("cutoff") Instant cutoff);
}
