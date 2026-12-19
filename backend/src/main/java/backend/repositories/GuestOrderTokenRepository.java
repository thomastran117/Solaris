package backend.repositories;

import backend.models.core.GuestOrderToken;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface GuestOrderTokenRepository extends JpaRepository<GuestOrderToken, UUID> {

    /** The guest user behind an order, when the token belongs to that order and is still valid. */
    @Query("SELECT o.user.id FROM Order o, GuestOrderToken t "
            + "WHERE o.id = :orderId AND o.user.guest = true "
            + "AND t.orderId = o.id AND t.tokenHash = :tokenHash AND t.expiresAt > :now")
    Optional<UUID> findGuestUserId(@Param("orderId") UUID orderId, @Param("tokenHash") String tokenHash,
                                   @Param("now") Instant now);

    @Transactional
    @Modifying
    @Query("DELETE FROM GuestOrderToken t WHERE t.expiresAt < :cutoff")
    int deleteExpiredBefore(@Param("cutoff") Instant cutoff);
}
