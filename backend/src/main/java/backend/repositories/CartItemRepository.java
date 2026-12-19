package backend.repositories;

import backend.models.core.CartItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface CartItemRepository extends JpaRepository<CartItem, UUID> {

    /** At most {@code CartServiceImpl.MAX_LINES} rows. */
    List<CartItem> findAllByUserIdOrderByAddedAtAscIdAsc(UUID userId);

    @Transactional
    @Modifying
    @Query("DELETE FROM CartItem i WHERE i.id = :id AND i.userId = :userId")
    int deleteOwned(@Param("userId") UUID userId, @Param("id") UUID id);

    @Transactional
    @Modifying
    @Query("DELETE FROM CartItem i WHERE i.userId = :userId AND i.lineKey IN :lineKeys")
    int deleteLines(@Param("userId") UUID userId, @Param("lineKeys") Collection<String> lineKeys);

    @Transactional
    @Modifying
    @Query("DELETE FROM CartItem i WHERE i.userId = :userId")
    int deleteAllOwned(@Param("userId") UUID userId);
}
