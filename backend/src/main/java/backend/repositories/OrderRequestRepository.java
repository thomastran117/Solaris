package backend.repositories;

import backend.models.core.OrderRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface OrderRequestRepository extends JpaRepository<OrderRequest, UUID> {

    Optional<OrderRequest> findByScopeAndKeyHash(String scope, String keyHash);

    /**
     * Claims a key for the calling transaction. A concurrent request with the same key waits here
     * until that transaction ends: if it committed this returns 0, if it rolled back this returns 1.
     */
    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO order_requests (id, scope, key_hash, request_hash, created_at)
            VALUES (:id, :scope, :keyHash, :requestHash, :now)
            ON CONFLICT (scope, key_hash) DO NOTHING
            """, nativeQuery = true)
    int claim(@Param("id") UUID id, @Param("scope") String scope, @Param("keyHash") String keyHash,
              @Param("requestHash") String requestHash, @Param("now") Instant now);

    /** Flushes first: the order row must exist before it can be referenced. */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(value = "UPDATE order_requests SET order_id = :orderId WHERE id = :id", nativeQuery = true)
    int linkOrder(@Param("id") UUID id, @Param("orderId") UUID orderId);

    @Transactional
    @Modifying
    @Query("DELETE FROM OrderRequest r WHERE r.orderId = :orderId")
    int releaseForOrder(@Param("orderId") UUID orderId);

    @Transactional
    @Modifying
    @Query("DELETE FROM OrderRequest r WHERE r.createdAt < :cutoff")
    int deleteCreatedBefore(@Param("cutoff") Instant cutoff);
}
