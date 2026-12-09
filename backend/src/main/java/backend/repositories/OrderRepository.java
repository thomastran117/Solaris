package backend.repositories;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import backend.models.core.Order;
import backend.models.enums.FulfillmentStatus;
import backend.models.enums.OrderStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface OrderRepository extends JpaRepository<Order, java.util.UUID>, OrderLockRepository {
    Page<Order> findAllByUserId(UUID userId, Pageable pageable);
    Optional<Order> findByIdAndUserId(java.util.UUID id, UUID userId);

    /**
     * Pessimistically locks the buyer's order row so concurrent return requests for the same order
     * are serialized — without it, two requests can both read the same already-returned quantity and
     * both pass the double-return guard, returning more than was ordered.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM Order o WHERE o.id = :id AND o.user.id = :userId")
    Optional<Order> findByIdAndUserIdForUpdate(@Param("id") java.util.UUID id, @Param("userId") UUID userId);
    Optional<Order> findFirstByUserIdOrderByCreatedAtDesc(UUID userId);

    @Query("SELECT o FROM Order o JOIN FETCH o.items WHERE o.id = :id AND o.user.id = :userId")
    Optional<Order> findByIdAndUserIdWithItems(@Param("id") java.util.UUID id, @Param("userId") UUID userId);

    /** Total orders placed by this user — feeds CouponAbuseEvaluator's first-order heuristic. */
    long countByUserId(UUID userId);

    long countByUserIdAndStatus(UUID userId, OrderStatus status);

    @Query("SELECT COUNT(DISTINCT o) FROM Order o JOIN o.items oi WHERE o.user.id = :userId AND oi.product.company.id = :companyId AND o.status = :status")
    long countByUserIdAndProductCompanyIdAndStatus(@Param("userId") UUID userId,
                                                   @Param("companyId") UUID companyId,
                                                   @Param("status") OrderStatus status);

    /**
     * Count of the user's orders that have moved past the just-created RESERVED state.
     * Used by {@code CouponAbuseEvaluator} so a "first order" check doesn't get fooled
     * by another in-flight RESERVED order placed in the same instant — both would have
     * incremented {@link #countByUserId} but neither has confirmed payment yet, so
     * neither is really a "prior" order.
     */
    @Query("SELECT COUNT(o) FROM Order o WHERE o.user.id = :userId AND o.status <> :excludeStatus")
    long countByUserIdExcludingStatus(@Param("userId") UUID userId,
                                      @Param("excludeStatus") OrderStatus excludeStatus);
    Optional<Order> findByPaymentIntentId(String paymentIntentId);
    Optional<Order> findByStripeInvoiceId(String stripeInvoiceId);
    Optional<Order> findByB2bQuoteId(UUID b2bQuoteId);
    Optional<Order> findByTrackingNumber(String trackingNumber);
    Page<Order> findAllByUserIdAndStatus(UUID userId, OrderStatus status, Pageable pageable);

    /**
     * Orders whose hold has run out and that still hold stock, in id order. Pass the last id of the
     * previous page as {@code after}, so an order that cannot be released yet never blocks the rest.
     */
    @Query("""
            SELECT o.id FROM Order o
            WHERE o.compensated = false
              AND o.id > :after
              AND (o.status = backend.models.enums.OrderStatus.FAILED
                   OR (o.status IN (backend.models.enums.OrderStatus.RESERVED,
                                    backend.models.enums.OrderStatus.UNDER_REVIEW)
                       AND o.reservationExpiresAt <= :now))
            ORDER BY o.id
            """)
    List<UUID> findExpiredHoldIds(@Param("now") Instant now, @Param("after") UUID after, Pageable page);

    /** The order, if {@link #findExpiredHoldIds} would still return it: its hold may have been renewed since. */
    @Query("""
            SELECT new backend.repositories.OrderPaymentView(o.id, o.status, o.paymentIntentId) FROM Order o
            WHERE o.id = :id
              AND o.compensated = false
              AND (o.status = backend.models.enums.OrderStatus.FAILED
                   OR (o.status IN (backend.models.enums.OrderStatus.RESERVED,
                                    backend.models.enums.OrderStatus.UNDER_REVIEW)
                       AND o.reservationExpiresAt <= :now))
            """)
    Optional<OrderPaymentView> findExpiredHold(@Param("id") UUID id, @Param("now") Instant now);

    /** Orders waiting for a payment whose hold is still running, in id order; see above for {@code after}. */
    @Query("""
            SELECT new backend.repositories.OrderPaymentView(o.id, o.status, o.paymentIntentId) FROM Order o
            WHERE o.compensated = false
              AND o.id > :after
              AND o.status = backend.models.enums.OrderStatus.RESERVED
              AND o.paymentIntentId IS NOT NULL
              AND o.createdAt <= :createdBefore
              AND o.reservationExpiresAt > :now
            ORDER BY o.id
            """)
    List<OrderPaymentView> findAwaitingPayment(@Param("createdBefore") Instant createdBefore,
                                               @Param("now") Instant now,
                                               @Param("after") UUID after, Pageable page);

    @Query("SELECT o.id FROM Order o WHERE o.paymentIntentId = :paymentIntentId")
    Optional<UUID> findIdByPaymentIntentId(@Param("paymentIntentId") String paymentIntentId);

    boolean existsByIdAndContactEmail(UUID id, String contactEmail);

    @Query("SELECT o.user.id FROM Order o WHERE o.id = :id")
    Optional<UUID> findUserIdById(@Param("id") UUID id);

    @Query("SELECT new backend.repositories.OrderPaymentView(o.id, o.status, o.paymentIntentId) "
            + "FROM Order o WHERE o.id = :id")
    Optional<OrderPaymentView> findPaymentViewById(@Param("id") UUID id);

    @Query("SELECT new backend.repositories.OrderPaymentView(o.id, o.status, o.paymentIntentId) "
            + "FROM Order o WHERE o.id = :id AND o.user.id = :userId")
    Optional<OrderPaymentView> findPaymentViewByIdAndUserId(@Param("id") UUID id, @Param("userId") UUID userId);

    @Query("SELECT DISTINCT o FROM Order o JOIN o.items oi WHERE oi.product.company.id = :companyId")
    Page<Order> findAllByProductCompanyId(@Param("companyId") java.util.UUID companyId, Pageable pageable);

    @Query("SELECT DISTINCT o FROM Order o JOIN o.items oi WHERE oi.product.company.id = :companyId AND o.status = :status")
    Page<Order> findAllByProductCompanyIdAndStatus(@Param("companyId") java.util.UUID companyId, @Param("status") OrderStatus status, Pageable pageable);

    /** Fulfillment queue filtered by requested delivery date (scheduled-delivery feature). */
    @Query("SELECT DISTINCT o FROM Order o JOIN o.items oi WHERE oi.product.company.id = :companyId AND o.preferredDeliveryDate = :date")
    Page<Order> findAllByProductCompanyIdAndPreferredDeliveryDate(@Param("companyId") java.util.UUID companyId, @Param("date") java.time.LocalDate date, Pageable pageable);

    /** Fulfillment queue filtered by both status and requested delivery date. */
    @Query("SELECT DISTINCT o FROM Order o JOIN o.items oi WHERE oi.product.company.id = :companyId AND o.status = :status AND o.preferredDeliveryDate = :date")
    Page<Order> findAllByProductCompanyIdAndStatusAndPreferredDeliveryDate(@Param("companyId") java.util.UUID companyId, @Param("status") OrderStatus status, @Param("date") java.time.LocalDate date, Pageable pageable);

    @Query("SELECT o FROM Order o JOIN o.items oi WHERE o.id = :orderId AND oi.product.company.id = :companyId")
    Optional<Order> findByIdAndProductCompanyId(@Param("orderId") java.util.UUID orderId, @Param("companyId") java.util.UUID companyId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM Order o JOIN o.items oi WHERE o.id = :orderId AND oi.product.company.id = :companyId")
    Optional<Order> findByIdAndProductCompanyIdForUpdate(@Param("orderId") java.util.UUID orderId, @Param("companyId") java.util.UUID companyId);

    /**
     * Atomically applies {@code delta} (may be negative) to {@code refundedAmountCents}
     * and floors the result at zero. The {@code clearAutomatically} flag forces JPA to
     * re-load the entity on next access so the in-memory Order isn't out of sync with
     * the column we just updated outside of dirty-checking.
     *
     * <p>Returns the affected row count (0 if {@code id} doesn't exist).
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Order o SET o.refundedAmountCents = " +
           "CASE WHEN o.refundedAmountCents + :delta < 0 THEN 0 ELSE o.refundedAmountCents + :delta END " +
           "WHERE o.id = :id")
    int addRefundAmountDelta(@Param("id") java.util.UUID id, @Param("delta") long delta);

    /**
     * FIFO: PAID orders that contain at least one BACKORDERED item for the given product.
     * Replaces the retired findBackordersByProductId (which queried BACKORDER-status orders).
     */
    @Query("SELECT DISTINCT o FROM Order o JOIN o.items i " +
           "WHERE o.status = backend.models.enums.OrderStatus.PAID " +
           "AND i.product.id = :productId " +
           "AND i.fulfillmentStatus = :backordered " +
           "ORDER BY o.createdAt ASC")
    List<Order> findPaidOrdersWithBackorderedProduct(
            @Param("productId") java.util.UUID productId,
            @Param("backordered") FulfillmentStatus backordered);

    /**
     * FIFO: PAID orders that contain at least one BACKORDERED item for the given variant.
     * Replaces the retired findBackordersByVariantId.
     */
    @Query("SELECT DISTINCT o FROM Order o JOIN o.items i " +
           "WHERE o.status = backend.models.enums.OrderStatus.PAID " +
           "AND i.variant.id = :variantId " +
           "AND i.fulfillmentStatus = :backordered " +
           "ORDER BY o.createdAt ASC")
    List<Order> findPaidOrdersWithBackorderedVariant(
            @Param("variantId") java.util.UUID variantId,
            @Param("backordered") FulfillmentStatus backordered);

    // -------------------------------------------------------------------------
    // SLA / Operations Dashboard support
    // -------------------------------------------------------------------------

    /**
     * Total distinct orders for the company in the window — denominator for backorder rate.
     * Counts orders by their {@code createdAt} timestamp.
     */
    @Query("SELECT COUNT(DISTINCT o) FROM Order o JOIN o.items i " +
           "WHERE i.product.company.id = :companyId " +
           "AND o.createdAt BETWEEN :from AND :to")
    long countOrdersInWindow(@Param("companyId") java.util.UUID companyId,
                             @Param("from") Instant from, @Param("to") Instant to);

    /**
     * Distinct orders in the window that contained at least one BACKORDERED item — numerator
     * for backorder rate on the SLA dashboard.
     */
    @Query("SELECT COUNT(DISTINCT o) FROM Order o JOIN o.items i " +
           "WHERE i.product.company.id = :companyId " +
           "AND o.createdAt BETWEEN :from AND :to " +
           "AND i.fulfillmentStatus = backend.models.enums.FulfillmentStatus.BACKORDERED")
    long countOrdersWithBackorderedItemsInWindow(@Param("companyId") java.util.UUID companyId,
                                                 @Param("from") Instant from, @Param("to") Instant to);

    /**
     * Review eligibility ("verified purchase"): true if the user has a SHIPPED/DELIVERED order
     * containing the product as a direct line item, a constituent of a purchased bundle, or a
     * selected component of a purchased kit.
     */
    @Query("""
            SELECT COUNT(o) > 0 FROM Order o JOIN o.items i
            WHERE o.user.id = :userId
              AND o.status IN (backend.models.enums.OrderStatus.SHIPPED, backend.models.enums.OrderStatus.DELIVERED)
              AND (
                    i.product.id = :productId
                 OR EXISTS (SELECT 1 FROM BundleItem bi WHERE bi.bundle = i.bundle AND bi.product.id = :productId)
                 OR EXISTS (SELECT 1 FROM OrderKitSelection ks WHERE ks.orderItem = i AND ks.product.id = :productId)
              )
            """)
    boolean existsDeliveredOrShippedOrderForProduct(@Param("userId") UUID userId,
                                                    @Param("productId") java.util.UUID productId);

    @Query("""
            SELECT oi.product.category, COUNT(oi)
            FROM Order o JOIN o.items oi
            WHERE o.user.id = :userId
              AND o.status IN (
                backend.models.enums.OrderStatus.PAID,
                backend.models.enums.OrderStatus.PACKED,
                backend.models.enums.OrderStatus.PARTIALLY_FULFILLED,
                backend.models.enums.OrderStatus.SHIPPED,
                backend.models.enums.OrderStatus.DELIVERED
              )
              AND oi.product.category IS NOT NULL
            GROUP BY oi.product.category
            ORDER BY COUNT(oi) DESC
            """)
    List<Object[]> findTopPurchasedCategoriesByUserId(@Param("userId") UUID userId);

    @Query("""
            SELECT oi.product.brand, COUNT(oi)
            FROM Order o JOIN o.items oi
            WHERE o.user.id = :userId
              AND o.status IN (
                backend.models.enums.OrderStatus.PAID,
                backend.models.enums.OrderStatus.PACKED,
                backend.models.enums.OrderStatus.PARTIALLY_FULFILLED,
                backend.models.enums.OrderStatus.SHIPPED,
                backend.models.enums.OrderStatus.DELIVERED
              )
              AND oi.product.brand IS NOT NULL
            GROUP BY oi.product.brand
            ORDER BY COUNT(oi) DESC
            """)
    List<Object[]> findTopPurchasedBrandsByUserId(@Param("userId") UUID userId);

    /**
     * Distinct products the user has bought, most recently purchased first.
     * <p>
     * Grouped rather than {@code SELECT DISTINCT ... ORDER BY o.createdAt}: PostgreSQL rejects
     * ordering a DISTINCT projection by a column outside the select list (SQLSTATE 42P10).
     * Grouping also makes the ordering well-defined, which it was not before — a product bought
     * more than once had several candidate {@code createdAt} values and MySQL picked arbitrarily.
     * {@code MAX(o.createdAt)} states the intended one.
     */
    @Query("""
            SELECT oi.product.id
            FROM Order o JOIN o.items oi
            WHERE o.user.id = :userId
              AND o.status IN (
                backend.models.enums.OrderStatus.PAID,
                backend.models.enums.OrderStatus.PACKED,
                backend.models.enums.OrderStatus.PARTIALLY_FULFILLED,
                backend.models.enums.OrderStatus.SHIPPED,
                backend.models.enums.OrderStatus.DELIVERED
              )
            GROUP BY oi.product.id
            ORDER BY MAX(o.createdAt) DESC
            """)
    List<UUID> findPurchasedProductIdsByUserId(@Param("userId") UUID userId, Pageable pageable);

    /** True if any non-terminal order contains at least one item with this bundle. */
    @Query("""
            SELECT COUNT(o) > 0 FROM Order o JOIN o.items oi
            WHERE oi.bundle.id = :bundleId
              AND o.status NOT IN (
                backend.models.enums.OrderStatus.DELIVERED,
                backend.models.enums.OrderStatus.CANCELLED,
                backend.models.enums.OrderStatus.REFUNDED,
                backend.models.enums.OrderStatus.FAILED
              )
            """)
    boolean existsActiveOrderWithBundle(@Param("bundleId") java.util.UUID bundleId);

    /** True if any non-terminal order contains at least one item with this kit. */
    @Query("""
            SELECT COUNT(o) > 0 FROM Order o JOIN o.items oi
            WHERE oi.kit.id = :kitId
              AND o.status NOT IN (
                backend.models.enums.OrderStatus.DELIVERED,
                backend.models.enums.OrderStatus.CANCELLED,
                backend.models.enums.OrderStatus.REFUNDED,
                backend.models.enums.OrderStatus.FAILED
              )
            """)
    boolean existsActiveOrderWithKit(@Param("kitId") java.util.UUID kitId);

    /** True if ANY order (including delivered/cancelled/refunded/failed history) references this bundle. */
    @Query("SELECT COUNT(o) > 0 FROM Order o JOIN o.items oi WHERE oi.bundle.id = :bundleId")
    boolean existsAnyOrderWithBundle(@Param("bundleId") java.util.UUID bundleId);

    /** True if ANY order (including delivered/cancelled/refunded/failed history) references this kit. */
    @Query("SELECT COUNT(o) > 0 FROM Order o JOIN o.items oi WHERE oi.kit.id = :kitId")
    boolean existsAnyOrderWithKit(@Param("kitId") java.util.UUID kitId);
}
