package backend.repositories;

import backend.models.core.Order;

import java.util.Optional;
import java.util.UUID;

public interface OrderLockRepository {

    /**
     * Locks the order row and returns its current state. A plain lock query is not enough: web
     * requests share one persistence context across transactions (open-in-view), so it could hand
     * back an entity cached before the lock was taken. Call it first in a transaction, because it
     * flushes and detaches everything already loaded.
     */
    Optional<Order> findFreshForUpdate(UUID id);
}
