package backend.repositories;

import backend.models.core.Cart;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

public interface CartRepository extends JpaRepository<Cart, UUID> {

    /** Locks the buyer's cart for the calling transaction, creating it when needed. */
    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO carts (user_id, updated_at) VALUES (:userId, :now)
            ON CONFLICT (user_id) DO UPDATE SET updated_at = EXCLUDED.updated_at
            """, nativeQuery = true)
    void lockOrCreate(@Param("userId") UUID userId, @Param("now") Instant now);

    /** Locks the buyer's cart for the calling transaction. Returns 0 when they have none. */
    @Transactional
    @Modifying
    @Query("UPDATE Cart c SET c.updatedAt = :now WHERE c.userId = :userId")
    int lock(@Param("userId") UUID userId, @Param("now") Instant now);
}
