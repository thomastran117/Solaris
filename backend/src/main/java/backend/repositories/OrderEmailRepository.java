package backend.repositories;

import backend.models.core.OrderEmail;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderEmailRepository extends JpaRepository<OrderEmail, UUID> {

    /** Queues an email once per order and type, in the caller's transaction. */
    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO order_email_outbox (id, order_id, type, created_at, next_attempt_at, attempts)
            VALUES (gen_random_uuid(), :orderId, :type, :now, :now, 0)
            ON CONFLICT (order_id, type) DO NOTHING
            """, nativeQuery = true)
    int enqueue(@Param("orderId") UUID orderId, @Param("type") String type, @Param("now") Instant now);

    /** {@code SKIP LOCKED}: several instances can relay without sending a row twice. */
    @Query(value = """
            SELECT * FROM order_email_outbox
            WHERE sent_at IS NULL AND next_attempt_at <= :now
            ORDER BY created_at
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<OrderEmail> claimDue(@Param("now") Instant now, @Param("limit") int limit);

    Optional<OrderEmail> findByOrderIdAndType(UUID orderId, String type);
}
