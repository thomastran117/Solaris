package backend.repositories;

import backend.models.core.Order;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;

import java.util.Optional;
import java.util.UUID;

class OrderLockRepositoryImpl implements OrderLockRepository {

    private final EntityManager entityManager;

    OrderLockRepositoryImpl(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    public Optional<Order> findFreshForUpdate(UUID id) {
        entityManager.flush();
        entityManager.clear();
        return entityManager.createQuery("SELECT o FROM Order o WHERE o.id = :id", Order.class)
                .setParameter("id", id)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultStream()
                .findFirst();
    }
}
