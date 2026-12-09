package backend.services.impl.orders;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import backend.annotations.retry.RetryOnConcurrency;
import backend.dtos.requests.order.CreateOrderRequest;
import backend.dtos.responses.general.PagedResponse;
import backend.dtos.responses.order.CompanyOrderResponse;
import backend.dtos.responses.order.OrderItemResponse;
import backend.dtos.responses.order.OrderResponse;
import backend.dtos.responses.risk.RiskAssessmentResponse;
import backend.dtos.responses.risk.RiskReviewResponse;
import backend.dtos.responses.risk.RiskSignalResponse;
import backend.dtos.requests.risk.RiskDecisionRequest;
import backend.exceptions.http.BadRequestException;
import backend.exceptions.http.ConflictException;
import backend.exceptions.http.ForbiddenException;
import backend.exceptions.http.ResourceNotFoundException;
import backend.exceptions.http.RiskStepUpRequiredException;
import backend.models.core.OrderEmail;
import backend.dtos.responses.order.PaymentStatusResponse;
import backend.models.core.BundleItem;
import backend.models.core.CommissionRecord;
import backend.models.core.InventoryAdjustment;
import backend.models.core.LocationStock;
import backend.models.core.MarketplaceVendor;
import backend.models.core.Order;
import backend.models.core.OrderCompensation;
import backend.models.core.OrderItem;
import backend.models.core.OrderItemAllocation;
import backend.models.core.SubOrder;
import backend.models.enums.SubOrderStatus;
import backend.models.enums.VendorStatus;
import backend.models.core.Product;
import backend.models.core.ProductBundle;
import backend.models.core.ProductVariant;
import backend.models.core.Subscription;
import backend.models.core.SubscriptionItem;
import backend.models.core.User;
import backend.models.core.Company;
import backend.models.core.Coupon;
import backend.models.core.CouponRedemption;
import backend.models.core.FailedPaymentAttempt;
import backend.models.core.PromotionRedemption;
import backend.models.core.PromotionRule;
import backend.models.core.RiskAssessment;
import backend.models.core.RiskReview;
import backend.dtos.requests.order.MarkSlotUnavailableRequest;
import backend.dtos.requests.order.ReturnOrderRequest;
import backend.dtos.requests.order.SetDeliverySlotRequest;
import backend.dtos.requests.order.ShipOrderRequest;
import backend.models.enums.DeliverySlotStatus;
import backend.models.enums.AdjustmentReason;
import backend.models.enums.CompensationStatus;
import backend.models.enums.CompensationType;
import backend.models.enums.DiscountStatus;
import backend.models.enums.FulfillmentMethod;
import backend.models.enums.FulfillmentStatus;
import backend.models.enums.LocationType;
import backend.models.enums.OrderStatus;
import backend.models.enums.ProductStatus;
import backend.models.enums.ProductType;
import backend.events.order.GiftCardIssueRequestedEvent;
import backend.models.enums.RiskAction;
import backend.models.enums.RiskAssessmentKind;
import backend.models.enums.RiskMode;
import backend.models.enums.RiskReviewStatus;
import backend.models.core.OrderKitSelection;
import backend.models.core.ProductKit;
import backend.repositories.BundleRepository;
import backend.repositories.CommissionRecordRepository;
import backend.repositories.ProductKitRepository;
import backend.repositories.CouponRepository;
import backend.repositories.VendorBalanceRepository;
import backend.repositories.MarketplaceVendorRepository;
import backend.repositories.OrderItemRepository;
import backend.repositories.SubOrderRepository;
import backend.services.impl.shipping.ParcelRequests;
import backend.services.intf.cart.CartService;
import backend.services.intf.checkout.CheckoutShippingService;
import backend.services.intf.customers.CustomerCreditService;
import backend.services.intf.giftcards.GiftCardService;
import backend.services.intf.pricing.CommissionEngine;
import backend.services.intf.promotions.LoyaltyService;
import backend.repositories.CouponPerUserCountRepository;
import backend.repositories.CouponRedemptionRepository;
import backend.repositories.CompanyRepository;
import backend.repositories.PromotionRedemptionRepository;
import backend.repositories.PromotionRuleRepository;
import backend.repositories.InventoryAdjustmentRepository;
import backend.repositories.InventoryLocationRepository;
import backend.dtos.shipping.ShippingRate;
import backend.dtos.shipping.ShippingRateRequest;
import backend.services.intf.shipping.ShippingRateService;
import backend.utils.GuestUsers;
import backend.utils.MoneyUtil;
import backend.utils.StripeMinimum;
import backend.repositories.LocationStockRepository;
import backend.repositories.OrderCompensationRepository;
import backend.repositories.OrderPaymentView;
import backend.repositories.OrderRepository;
import backend.repositories.OrderEmailRepository;
import backend.repositories.OrderRequestRepository;
import backend.repositories.ProductRepository;
import backend.repositories.ProductVariantRepository;
import backend.repositories.FailedPaymentAttemptRepository;
import backend.repositories.RiskAssessmentRepository;
import backend.repositories.RiskReviewRepository;
import backend.repositories.UserRepository;
import backend.repositories.PromotionPerUserCountRepository;
import backend.dtos.requests.return_.BuyerReturnItemRequest;
import backend.dtos.requests.return_.MerchantInitiateReturnRequest;
import backend.models.core.InventoryLocation;
import backend.models.enums.AllocationStrategy;
import backend.events.activity.ActivityType;
import backend.events.activity.UserActivityEvent;
import backend.services.impl.inventory.StockAlertService;
import backend.dtos.responses.order.OrderStatusHistoryResponse;
import backend.events.notification.NotificationEvent;
import backend.events.order.OrderFulfillmentEvent;
import backend.models.core.OrderStatusHistory;
import backend.models.enums.OrderHistoryEventType;
import backend.repositories.OrderStatusHistoryRepository;
import backend.services.intf.ActivityEventPublisher;
import backend.services.intf.company.CompanyAccessService;
import backend.services.intf.orders.OrderFulfillmentEventPublisher;
import backend.services.intf.OutboundWebhookEventPublisher;
import backend.events.webhook.OutboundWebhookEvent;
import backend.models.enums.WebhookEventType;
import backend.services.intf.orders.TrackingService;
import backend.services.intf.inventory.AllocationService;
import backend.services.intf.CacheService;
import backend.models.enums.CompanyCapability;
import backend.services.intf.auth.DeviceService;
import backend.services.intf.support.EmailService;
import backend.services.intf.auth.EmailVerificationService;
import backend.services.intf.orders.OrderService;
import backend.services.intf.payments.PaymentService;
import backend.services.intf.payments.PaymentService.PaymentIntentResult;
import backend.services.intf.pricing.PricingEngine;
import backend.services.intf.returns.ReturnService;
import backend.services.intf.pricing.RiskEngine;
import backend.services.risk.RiskAssessmentResult;
import backend.services.risk.RiskContext;
import backend.services.risk.RiskSignal;
import backend.configurations.environment.RiskProperties;
import backend.http.ClientInfo;
import backend.http.ClientRequestContext;
import backend.services.pricing.AppliedPromotion;
import backend.services.pricing.CartContext;
import backend.services.pricing.CartLine;
import backend.services.pricing.CheckoutTotals;
import backend.services.pricing.KitPricing;
import backend.services.pricing.LineBreakdown;
import backend.services.pricing.PricingResult;
import backend.services.pricing.ResolvedTaxRate;
import backend.services.pricing.TaxDestination;
import backend.services.pricing.TaxJurisdiction;
import backend.events.order.OrderReservationExpiredEvent;
import backend.events.order.SseStatusUpdateEvent;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class OrderServiceImpl implements OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderServiceImpl.class);

    private static final String LOCK_PREFIX = "lock:product:";
    private static final String VARIANT_LOCK_PREFIX = "lock:variant:";
    private static final int LOCK_RETRY_ATTEMPTS = 5;
    private static final long LOCK_RETRY_DELAY_MS = 100;
    /** Compensation rows are retried until they have used this many attempts. */
    static final int MAX_COMPENSATION_ATTEMPTS = 5;

    @Value("${app.lock.ttl-seconds:60}")
    private long lockTtlSeconds;
    private static final Set<String> SORTABLE_FIELDS = Set.of("createdAt", "totalAmount");

    @Value("${app.order.reservation.ttl-seconds:900}")
    private int reservationTtlSeconds;

    /** How long an unpaid order holds its stock. */
    @Value("${app.order.stale-minutes:15}")
    private long holdMinutes;

    /** How long an order may wait for a merchant's risk decision before its stock is released. */
    @Value("${app.order.review-hold-hours:72}")
    private long reviewHoldHours;

    /** How long the buyer has to pay once a held order is approved. */
    @Value("${app.order.review-approved-hold-hours:24}")
    private long reviewApprovedHoldHours;

    private final OrderRepository orderRepository;
    private final OrderCompensationRepository compensationRepository;
    private final ProductRepository productRepository;
    private final ProductVariantRepository variantRepository;
    private final LocationStockRepository locationStockRepository;
    private final InventoryAdjustmentRepository adjustmentRepository;
    private final InventoryLocationRepository locationRepository;
    private final BundleRepository bundleRepository;
    private final ProductKitRepository kitRepository;
    private final UserRepository userRepository;
    private final CompanyRepository companyRepository;
    private final CouponRepository couponRepository;
    private final CouponRedemptionRepository couponRedemptionRepository;
    private final CouponPerUserCountRepository couponPerUserCountRepository;
    private final PromotionRuleRepository promotionRuleRepository;
    private final PromotionRedemptionRepository promotionRedemptionRepository;
    private final PricingEngine pricingEngine;
    private final backend.services.intf.pricing.TaxService taxService;
    private final PaymentService paymentService;
    private final CacheService cacheService;
    private final StockAlertService stockAlertService;
    private final EmailService emailService;
    private final AllocationService allocationService;
    private final RiskEngine riskEngine;
    private final RiskAssessmentRepository riskAssessmentRepository;
    private final RiskReviewRepository riskReviewRepository;
    private final FailedPaymentAttemptRepository failedPaymentAttemptRepository;
    private final RiskProperties riskProperties;
    private final DeviceService deviceService;
    private final EmailVerificationService emailVerificationService;
    private final MarketplaceVendorRepository marketplaceVendorRepository;
    private final SubOrderRepository subOrderRepository;
    private final OrderItemRepository orderItemRepository;
    private final CommissionEngine commissionEngine;
    private final CommissionRecordRepository commissionRecordRepository;
    private final VendorBalanceRepository vendorBalanceRepository;
    private final LoyaltyService loyaltyService;
    private final ActivityEventPublisher activityEventPublisher;
    private final CompanyAccessService companyAccessService;
    private final OrderFulfillmentEventPublisher fulfillmentEventPublisher;
    private final TrackingService trackingService;
    private final OrderRequestRepository orderRequestRepository;
    private final CartService cartService;
    private final CheckoutShippingService checkoutShippingService;
    private final CustomerCreditService creditService;
    private final GiftCardService giftCardService;
    private final OrderEmailRepository orderEmailRepository;
    private backend.kafka.producers.NotificationEventPublisher notificationEventPublisher;
    private OutboundWebhookEventPublisher outboundWebhookEventPublisher;
    private backend.services.intf.marketing.WorkflowEnrollmentService workflowEnrollmentService;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper = new com.fasterxml.jackson.databind.ObjectMapper();
    private ReturnService returnService;
    private PromotionPerUserCountRepository promotionPerUserCountRepository;
    /** Self-proxy for transactional self-invocation (createOrder orchestrates reserve/attach across separate transactions). */
    private OrderServiceImpl self;

    public OrderServiceImpl(
            OrderRepository orderRepository,
            OrderCompensationRepository compensationRepository,
            ProductRepository productRepository,
            ProductVariantRepository variantRepository,
            LocationStockRepository locationStockRepository,
            InventoryAdjustmentRepository adjustmentRepository,
            InventoryLocationRepository locationRepository,
            BundleRepository bundleRepository,
            ProductKitRepository kitRepository,
            UserRepository userRepository,
            CompanyRepository companyRepository,
            CouponRepository couponRepository,
            CouponRedemptionRepository couponRedemptionRepository,
            CouponPerUserCountRepository couponPerUserCountRepository,
            PromotionRuleRepository promotionRuleRepository,
            PromotionRedemptionRepository promotionRedemptionRepository,
            PricingEngine pricingEngine,
            backend.services.intf.pricing.TaxService taxService,
            PaymentService paymentService,
            CacheService cacheService,
            StockAlertService stockAlertService,
            EmailService emailService,
            AllocationService allocationService,
            RiskEngine riskEngine,
            RiskAssessmentRepository riskAssessmentRepository,
            RiskReviewRepository riskReviewRepository,
            FailedPaymentAttemptRepository failedPaymentAttemptRepository,
            RiskProperties riskProperties,
            DeviceService deviceService,
            EmailVerificationService emailVerificationService,
            MarketplaceVendorRepository marketplaceVendorRepository,
            SubOrderRepository subOrderRepository,
            OrderItemRepository orderItemRepository,
            CommissionEngine commissionEngine,
            CommissionRecordRepository commissionRecordRepository,
            VendorBalanceRepository vendorBalanceRepository,
            LoyaltyService loyaltyService,
            ActivityEventPublisher activityEventPublisher,
            CompanyAccessService companyAccessService,
            OrderFulfillmentEventPublisher fulfillmentEventPublisher,
            TrackingService trackingService,
            OrderRequestRepository orderRequestRepository,
            CartService cartService,
            CheckoutShippingService checkoutShippingService,
            CustomerCreditService creditService,
            GiftCardService giftCardService,
            OrderEmailRepository orderEmailRepository) {
        this.orderRepository = orderRepository;
        this.compensationRepository = compensationRepository;
        this.productRepository = productRepository;
        this.variantRepository = variantRepository;
        this.locationStockRepository = locationStockRepository;
        this.adjustmentRepository = adjustmentRepository;
        this.locationRepository = locationRepository;
        this.bundleRepository = bundleRepository;
        this.kitRepository = kitRepository;
        this.userRepository = userRepository;
        this.companyRepository = companyRepository;
        this.couponRepository = couponRepository;
        this.couponRedemptionRepository = couponRedemptionRepository;
        this.couponPerUserCountRepository = couponPerUserCountRepository;
        this.promotionRuleRepository = promotionRuleRepository;
        this.promotionRedemptionRepository = promotionRedemptionRepository;
        this.pricingEngine = pricingEngine;
        this.taxService = taxService;
        this.paymentService = paymentService;
        this.cacheService = cacheService;
        this.stockAlertService = stockAlertService;
        this.emailService = emailService;
        this.allocationService = allocationService;
        this.riskEngine = riskEngine;
        this.riskAssessmentRepository = riskAssessmentRepository;
        this.riskReviewRepository = riskReviewRepository;
        this.failedPaymentAttemptRepository = failedPaymentAttemptRepository;
        this.riskProperties = riskProperties;
        this.deviceService = deviceService;
        this.emailVerificationService = emailVerificationService;
        this.marketplaceVendorRepository = marketplaceVendorRepository;
        this.subOrderRepository = subOrderRepository;
        this.orderItemRepository = orderItemRepository;
        this.commissionEngine = commissionEngine;
        this.commissionRecordRepository = commissionRecordRepository;
        this.vendorBalanceRepository = vendorBalanceRepository;
        this.loyaltyService = loyaltyService;
        this.activityEventPublisher = activityEventPublisher;
        this.companyAccessService = companyAccessService;
        this.fulfillmentEventPublisher = fulfillmentEventPublisher;
        this.trackingService = trackingService;
        this.orderRequestRepository = orderRequestRepository;
        this.cartService = cartService;
        this.checkoutShippingService = checkoutShippingService;
        this.creditService = creditService;
        this.giftCardService = giftCardService;
        this.orderEmailRepository = orderEmailRepository;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setNotificationEventPublisher(backend.kafka.producers.NotificationEventPublisher publisher) {
        this.notificationEventPublisher = publisher;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setOutboundWebhookEventPublisher(OutboundWebhookEventPublisher publisher) {
        this.outboundWebhookEventPublisher = publisher;
    }

    /** Setter injection breaks the circular dependency: ReturnService → OrderServiceImpl → ReturnService. */
    @org.springframework.beans.factory.annotation.Autowired
    public void setReturnService(ReturnService returnService) {
        this.returnService = returnService;
    }

    private ShippingRateService shippingRateService;

    /**
     * Required: the {@code @Service} is always present in the running context. Setter injection here
     * matches this class's established pattern for additional (non-constructor) collaborators, keeping
     * the already-large constructor manageable. Marked required so a missing bean fails fast at startup
     * rather than NPE-ing per request.
     */
    @org.springframework.beans.factory.annotation.Autowired
    public void setShippingRateService(ShippingRateService shippingRateService) {
        this.shippingRateService = shippingRateService;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setPromotionPerUserCountRepository(PromotionPerUserCountRepository repo) {
        this.promotionPerUserCountRepository = repo;
    }

    /**
     * Injects this bean's own proxy so {@code createOrder} can invoke its transactional
     * helpers ({@code reserveOrder}, {@code attachPaymentIntent}, {@code failReservedOrder})
     * across distinct transactions. {@code @Lazy} breaks the self-referential cycle at startup.
     */
    @org.springframework.beans.factory.annotation.Autowired
    public void setSelf(@org.springframework.context.annotation.Lazy OrderServiceImpl self) {
        this.self = self;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setWorkflowEnrollmentService(backend.services.intf.marketing.WorkflowEnrollmentService service) {
        this.workflowEnrollmentService = service;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setEventPublisher(ApplicationEventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    private ApplicationEventPublisher eventPublisher;
    private OrderStatusHistoryRepository orderStatusHistoryRepository;
    private StringRedisTemplate stringRedisTemplate;

    @org.springframework.beans.factory.annotation.Autowired
    public void setOrderStatusHistoryRepository(OrderStatusHistoryRepository repo) {
        this.orderStatusHistoryRepository = repo;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setStringRedisTemplate(StringRedisTemplate template) {
        this.stringRedisTemplate = template;
    }

    /**
     * Orchestrates order creation across two transactions so the external Stripe call
     * never runs inside the stock-reservation transaction (which would pin a DB connection
     * and hold Redis stock locks across a network round-trip):
     * <ol>
     *   <li>{@code reserveOrder} (T1): validate, reserve stock, persist the RESERVED order.</li>
     *   <li>create the Stripe PaymentIntent with no DB transaction or locks held.</li>
     *   <li>{@code attachPaymentIntent} (T2): persist the intent id and send the receipt.</li>
     * </ol>
     * If the PaymentIntent call fails after T1 commits, {@code failReservedOrder} marks the
     * order FAILED and restores the already-committed stock.
     */
    @Override
    public OrderResponse createOrder(UUID userId, CreateOrderRequest request) {
        return createOrder(userId, request, null);
    }

    @Override
    public OrderResponse createOrder(UUID userId, CreateOrderRequest request, String idempotencyKey) {
        OrderReservation reservation;
        if (StringUtils.hasText(idempotencyKey)) {
            reservation = self().reserveOrderOnce(userId, request, idempotencyKey);
            if (reservation == null) {
                // The same request was already committed, possibly a moment ago by a double click.
                return findOrderForKey(userId, request, idempotencyKey)
                        .orElseThrow(() -> new ConflictException("Your order could not be placed. Please try again."));
            }
        } else {
            reservation = self().reserveOrder(userId, request);
        }
        return setUpPayment(userId, reservation);
    }

    @Override
    public PaymentStatusResponse getPaymentStatus(UUID orderId, UUID userId) {
        OrderPaymentView view = orderRepository.findPaymentViewByIdAndUserId(orderId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        String stripeStatus = null;
        if (view.status() == OrderStatus.RESERVED && view.paymentIntentId() != null) {
            try {
                PaymentIntentResult intent = paymentService.retrievePaymentIntent(view.paymentIntentId());
                stripeStatus = intent.status();
                if ("succeeded".equals(stripeStatus)) {
                    runQueuedRefund(self().recordCollectedPayment(orderId, intent));
                }
            } catch (RuntimeException e) {
                log.warn("[ORDER] Could not ask Stripe about order {}: {}", orderId, e.getMessage());
            }
        }
        return self().paymentStatus(orderId, stripeStatus);
    }

    @Transactional(readOnly = true)
    public PaymentStatusResponse paymentStatus(UUID orderId, String stripeStatus) {
        Order order = orderRepository.findById(orderId).orElseThrow();
        // Having been paid isn't having been refunded: a refund can still be queued, or failing.
        boolean refundOwed = (order.getStatus() == OrderStatus.CANCELLED || order.getStatus() == OrderStatus.FAILED)
                && compensationRepository.existsByOrderIdAndTypeAndStatusNot(
                        orderId, CompensationType.PAYMENT_REFUND, CompensationStatus.COMPLETED);
        PaymentStatusResponse.PaymentStatus status = refundOwed
                ? PaymentStatusResponse.PaymentStatus.REFUND_PENDING
                : paymentStatusOf(order, stripeStatus);
        PaymentStatusResponse.ReceiptStatus receipt = orderEmailRepository
                .findByOrderIdAndType(orderId, OrderEmail.RECEIPT)
                .map(email -> email.getSentAt() != null
                        ? PaymentStatusResponse.ReceiptStatus.SENT : PaymentStatusResponse.ReceiptStatus.PENDING)
                .orElse(PaymentStatusResponse.ReceiptStatus.NONE);
        boolean held = order.getStatus() == OrderStatus.RESERVED || order.getStatus() == OrderStatus.UNDER_REVIEW;
        return new PaymentStatusResponse(orderId, status, order.getStatus().name(), order.getTotalAmount(),
                order.getCurrency(), held ? order.getReservationExpiresAt() : null, receipt);
    }

    private PaymentStatusResponse.PaymentStatus paymentStatusOf(Order order, String stripeStatus) {
        return switch (order.getStatus()) {
            case RESERVED -> "processing".equals(stripeStatus) ? PaymentStatusResponse.PaymentStatus.PROCESSING
                    : "requires_payment_method".equals(stripeStatus)
                            && failedPaymentAttemptRepository.existsByOrderId(order.getId())
                    ? PaymentStatusResponse.PaymentStatus.FAILED_RETRYABLE
                    : PaymentStatusResponse.PaymentStatus.PENDING;
            case UNDER_REVIEW -> PaymentStatusResponse.PaymentStatus.UNDER_REVIEW;
            case FAILED -> order.getCancellationReason() == backend.models.enums.CancellationReason.STALE_TIMEOUT
                    ? PaymentStatusResponse.PaymentStatus.EXPIRED : PaymentStatusResponse.PaymentStatus.FAILED;
            case CANCELLED -> order.getRefundedAmountCents() > 0 || order.getPaidAt() != null
                    ? PaymentStatusResponse.PaymentStatus.REFUNDED : PaymentStatusResponse.PaymentStatus.CANCELLED;
            case REFUNDED -> PaymentStatusResponse.PaymentStatus.REFUNDED;
            default -> PaymentStatusResponse.PaymentStatus.SUCCEEDED;
        };
    }

    @Override
    public OrderResponse createGuestOrder(String contactEmail, CreateOrderRequest request, String idempotencyKey) {
        OrderReservation reservation = self().reserveGuestOrderOnce(contactEmail, request, idempotencyKey);
        if (reservation == null) {
            return findGuestOrderForKey(contactEmail, request, idempotencyKey)
                    .orElseThrow(() -> new ConflictException("Your order could not be placed. Please try again."));
        }
        return setUpPayment(reservation.order() != null ? reservation.order().getUser().getId() : null, reservation);
    }

    /** The part of order creation after the stock is reserved. */
    private OrderResponse setUpPayment(UUID userId, OrderReservation reservation) {
        // Terminal outcome inside T1 (e.g. order parked UNDER_REVIEW) needs no PaymentIntent.
        if (reservation.response() != null) {
            return reservation.response();
        }

        Order reserved = reservation.order();
        if (reservation.amountInCents() == 0) {
            OrderResponse response;
            try {
                response = self().completeFreeOrder(reserved.getId());
            } catch (Exception e) {
                failReservedOrderQuietly(reserved, "Failed to complete free order: " + e.getMessage(), null);
                throw e;
            }
            return response;
        }

        PaymentIntentResult paymentIntent;
        try {
            paymentIntent = paymentService.createPaymentIntent(
                    reservation.amountInCents(),
                    reservation.currency(),
                    null,
                    Map.of("user_id", String.valueOf(userId),
                           "order_id", String.valueOf(reserved.getId()))
            );
        } catch (Exception e) {
            // The reservation already committed, so rolling back is not an option — restore the
            // committed stock, coupon/loyalty usage, and mark the order FAILED before surfacing the
            // original error. No PaymentIntent exists yet, so there is nothing to cancel.
            failReservedOrderQuietly(reserved, "Payment intent creation failed: " + e.getMessage(), null);
            throw e;
        }

        OrderResponse response;
        try {
            response = self().attachPaymentIntent(reserved, paymentIntent);
        } catch (Exception e) {
            // The PaymentIntent exists at Stripe but could not be persisted on the order. Hand the
            // orphaned intent id to failReservedOrder so it is cancelled (and recorded as a
            // retryable PAYMENT_CANCEL compensation if the cancel itself fails) and the committed
            // stock/coupon/loyalty are restored so the customer is never charged.
            failReservedOrderQuietly(reserved,
                    "Failed to attach payment intent: " + e.getMessage(), paymentIntent.id());
            throw e;
        }

        // The receipt follows once the order is paid (markPaid).
        return response;
    }

    /** Discounts covered the whole order: there is nothing to charge, so Stripe is not involved. */
    @Transactional
    public OrderResponse completeFreeOrder(UUID orderId) {
        Order order = lockOrder(orderId);
        if (order.getStatus() == OrderStatus.PAID) return toResponse(order); // a retried request got here first
        if (order.getStatus() != OrderStatus.RESERVED || order.getPaymentIntentId() != null
                || order.getTotalAmount().signum() != 0) {
            throw new ConflictException("The order can no longer be completed (status: " + order.getStatus() + ")");
        }
        removeFromCart(order);
        publishOrderWebhookEvent(order, WebhookEventType.ORDER_CREATED);
        markPaid(order);
        return toResponse(order);
    }

    /**
     * {@link #reserveOrder} guarded by the key. The claim comes first, so a concurrent duplicate
     * waits for this transaction before it touches any stock.
     *
     * @return null when the key has already been used
     */
    @Transactional
    public OrderReservation reserveOrderOnce(UUID userId, CreateOrderRequest request, String idempotencyKey) {
        UUID claimId = UUID.randomUUID();
        int claimed = orderRequestRepository.claim(claimId, OrderRequestKeys.userScope(userId),
                OrderRequestKeys.keyHash(idempotencyKey), OrderRequestKeys.fingerprint(request), Instant.now());
        if (claimed == 0) return null;

        return link(claimId, reserveOrder(userId, request));
    }

    /**
     * As {@link #reserveOrderOnce}. The guest's users row is created in the same transaction, so a
     * refused order leaves nothing behind.
     */
    @Transactional
    public OrderReservation reserveGuestOrderOnce(String contactEmail, CreateOrderRequest request, String idempotencyKey) {
        UUID claimId = UUID.randomUUID();
        int claimed = orderRequestRepository.claim(claimId, OrderRequestKeys.guestScope(contactEmail),
                OrderRequestKeys.keyHash(idempotencyKey), OrderRequestKeys.fingerprint(request), Instant.now());
        if (claimed == 0) return null;

        User guest = new User();
        guest.setGuest(true);
        guest.setEmail(GuestUsers.newPlaceholderEmail());
        return link(claimId, reserve(userRepository.save(guest), request, contactEmail));
    }

    private OrderReservation link(UUID claimId, OrderReservation reservation) {
        orderRequestRepository.linkOrder(claimId, reservation.response() != null
                ? reservation.response().getId() : reservation.order().getId());
        return reservation;
    }

    @Override
    public java.util.Optional<OrderResponse> findOrderForKey(UUID userId, CreateOrderRequest request,
                                                             String idempotencyKey) {
        if (!StringUtils.hasText(idempotencyKey)) return java.util.Optional.empty();
        return findPriorOrder(OrderRequestKeys.userScope(userId), request, idempotencyKey)
                .map(orderId -> resumeOrder(orderId, userId));
    }

    @Override
    public java.util.Optional<OrderResponse> findGuestOrderForKey(String contactEmail, CreateOrderRequest request,
                                                                  String idempotencyKey) {
        return findPriorOrder(OrderRequestKeys.guestScope(contactEmail), request, idempotencyKey)
                .map(orderId -> resumeOrder(orderId, orderRepository.findUserIdById(orderId).orElseThrow()));
    }

    private java.util.Optional<UUID> findPriorOrder(String scope, CreateOrderRequest request, String idempotencyKey) {
        return orderRequestRepository
                .findByScopeAndKeyHash(scope, OrderRequestKeys.keyHash(idempotencyKey))
                .map(prior -> {
                    if (!prior.getRequestHash().equals(OrderRequestKeys.fingerprint(request))) {
                        throw new ConflictException("This Idempotency-Key was already used for a different order");
                    }
                    return prior.getOrderId();
                });
    }

    /**
     * Returns an order that was already created, first finishing its payment setup if the server
     * stopped in between. The original request may still be doing the same: Stripe gives both the
     * same intent, and a failure here leaves the order alone because it is not ours to close.
     */
    private OrderResponse resumeOrder(UUID orderId, UUID userId) {
        OrderPaymentView view = orderRepository.findPaymentViewByIdAndUserId(orderId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        if (view.status() == OrderStatus.RESERVED && view.paymentIntentId() == null) {
            try {
                Order order = orderRepository.findById(orderId).orElseThrow();
                if (order.getTotalAmount().signum() == 0) return self().completeFreeOrder(orderId);
                PaymentIntentResult intent = paymentService.createPaymentIntent(
                        MoneyUtil.toCents(order.getTotalAmount()), order.getCurrency(), null,
                        Map.of("user_id", String.valueOf(userId), "order_id", String.valueOf(orderId)));
                return self().attachPaymentIntent(order, intent);
            } catch (RuntimeException e) {
                log.warn("[ORDER] Could not finish payment setup of order {}: {}", orderId, e.getMessage());
                throw new ConflictException("Your order is still being processed. Please try again in a moment.");
            }
        }
        return getOrder(orderId, userId);
    }

    /**
     * Fails a reserved order whose payment step broke, and voids an intent that was created at
     * Stripe but never saved on the order. Failures here are logged, not thrown, so the caller can
     * surface the original error. If the release itself fails the order simply stays RESERVED and
     * {@link #expireUnpaidOrder} releases it when its hold runs out.
     */
    private void failReservedOrderQuietly(Order reserved, String reason, String orphanPaymentIntentId) {
        try {
            self().failReservedOrder(reserved, reason);
        } catch (Exception compEx) {
            log.error("[ORDER] Failed to compensate order {} after payment failure: {}",
                    reserved.getId(), compEx.getMessage());
        }
        if (orphanPaymentIntentId != null) {
            try {
                self().cancelOrphanedIntent(reserved.getId(), orphanPaymentIntentId);
            } catch (Exception cancelEx) {
                log.error("[ORDER] Failed to cancel orphaned payment intent {} for order {}: {}",
                        orphanPaymentIntentId, reserved.getId(), cancelEx.getMessage());
            }
        }
    }

    /**
     * Returns this bean's transactional proxy for self-invocation, falling back to {@code this}
     * when no proxy was injected (e.g. plain unit tests with no Spring context). In production
     * {@code self} is always wired by {@link #setSelf}, so the helper calls cross real
     * transaction boundaries; in unit tests the fallback simply runs the logic inline.
     */
    private OrderServiceImpl self() {
        return self != null ? self : this;
    }

    /**
     * Transaction T1 of {@link #createOrder}: validates the request, reserves stock under
     * Redis locks, and persists the order as RESERVED. Returns a {@link OrderReservation}
     * describing whether the order is terminal (already has its final response) or pending
     * a PaymentIntent. Never creates a PaymentIntent — that is done by the caller outside
     * this transaction.
     */
    @Transactional
    public OrderReservation reserveOrder(UUID userId, CreateOrderRequest request) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + userId));
        return reserve(user, request, null);
    }

    /** @param contactEmail set for guests, who get no benefits that depend on knowing the customer */
    private OrderReservation reserve(User user, CreateOrderRequest request, String contactEmail) {
        UUID userId = user.getId();
        boolean guest = contactEmail != null;
        if (guest && (Boolean.TRUE.equals(request.getUseStoreCredit())
                || (request.getLoyaltyPointsToRedeem() != null && request.getLoyaltyPointsToRedeem() > 0))) {
            throw new BadRequestException("Sign in to use points or store credit");
        }

        List<CreateOrderRequest.OrderItemRequest> itemRequests = request.getItems();

        // Premium tier: free users capped at 50 items per order
        if (user.getTier() == backend.models.enums.UserTier.FREE && itemRequests.size() > 50) {
            throw new backend.exceptions.http.PremiumRequiredException(
                    "Free accounts are limited to 50 items per order. Upgrade to Premium for up to 200 items.");
        }

        // Validate: each item must have exactly one of productId, bundleId, or kitId
        for (CreateOrderRequest.OrderItemRequest ir : itemRequests) {
            int typeCount = (ir.getProductId() != null ? 1 : 0)
                    + (ir.getBundleId() != null ? 1 : 0)
                    + (ir.getKitId() != null ? 1 : 0);
            if (typeCount == 0) {
                throw new BadRequestException("Each order item must specify either a productId, a bundleId, or a kitId");
            }
            if (typeCount > 1) {
                throw new BadRequestException("Each order item must specify exactly one of productId, bundleId, or kitId");
            }
        }

        String currency = request.getCurrency() != null ? request.getCurrency().toLowerCase() : "usd";
        if (!MoneyUtil.isCentCurrency(currency)) {
            throw new BadRequestException("Currency " + currency.toUpperCase() + " is not supported");
        }

        // Resolve fulfillment method and validate address/location before acquiring stock locks
        FulfillmentMethod fulfillmentMethod = request.getFulfillmentMethod() != null
                ? request.getFulfillmentMethod() : FulfillmentMethod.DELIVERY;

        InventoryLocation resolvedPickupLocation = null;
        if (fulfillmentMethod == FulfillmentMethod.DELIVERY) {
            if (!StringUtils.hasText(request.getShipRecipientName())
                    || !StringUtils.hasText(request.getShipStreet())
                    || !StringUtils.hasText(request.getShipCity())
                    || !StringUtils.hasText(request.getShipPostalCode())
                    || !StringUtils.hasText(request.getShipCountry())) {
                throw new BadRequestException(
                        "Shipping address (recipientName, street, city, postalCode, country) is required for delivery orders");
            }
        } else {
            if (request.getPickupLocationId() == null) {
                throw new BadRequestException("A pickup location must be specified for pickup orders");
            }
            resolvedPickupLocation = locationRepository.findById(request.getPickupLocationId())
                    .orElseThrow(() -> new ResourceNotFoundException(
                            "Pickup location not found with id: " + request.getPickupLocationId()));
            if (!resolvedPickupLocation.isActive()) {
                throw new BadRequestException("The selected pickup location is not currently active");
            }
            if (resolvedPickupLocation.getType() == LocationType.WAREHOUSE) {
                throw new BadRequestException("The selected location does not support in-store pickup");
            }
        }

        List<CreateOrderRequest.OrderItemRequest> productItemRequests = itemRequests.stream()
                .filter(i -> i.getBundleId() == null && i.getKitId() == null).toList();
        List<CreateOrderRequest.OrderItemRequest> bundleItemRequests = itemRequests.stream()
                .filter(i -> i.getBundleId() != null).toList();
        List<CreateOrderRequest.OrderItemRequest> kitItemRequests = itemRequests.stream()
                .filter(i -> i.getKitId() != null).toList();

        // Resolve and validate bundles before locking (fail fast)
        Map<UUID, ProductBundle> resolvedBundles = new HashMap<>();
        for (CreateOrderRequest.OrderItemRequest ir : bundleItemRequests) {
            UUID bundleId = ir.getBundleId();
            if (resolvedBundles.containsKey(bundleId)) continue;
            ProductBundle bundle = bundleRepository.findById(bundleId)
                    .orElseThrow(() -> new ResourceNotFoundException("Bundle not found with id: " + bundleId));
            if (bundle.getStatus() != backend.models.enums.ProductStatus.ACTIVE || !bundle.isListed()) {
                throw new BadRequestException("Bundle '" + bundle.getName() + "' is not available for purchase");
            }
            requireCurrency(bundle.getCurrency(), currency, bundle.getName());
            resolvedBundles.put(bundleId, bundle);
        }

        // Resolve and validate kits before locking (fail fast)
        Map<UUID, ProductKit> resolvedKits = new HashMap<>();
        for (CreateOrderRequest.OrderItemRequest ir : kitItemRequests) {
            UUID kitId = ir.getKitId();
            if (resolvedKits.containsKey(kitId)) continue;
            ProductKit kit = kitRepository.findById(kitId)
                    .orElseThrow(() -> new ResourceNotFoundException("Kit not found with id: " + kitId));
            if (kit.getStatus() != backend.models.enums.ProductStatus.ACTIVE || !kit.isListed()) {
                throw new BadRequestException("Kit '" + kit.getName() + "' is not available for purchase");
            }
            requireCurrency(kit.getCurrency(), currency, kit.getName());
            resolvedKits.put(kitId, kit);
        }

        // Collect product IDs from product items
        List<UUID> productIds = productItemRequests.stream()
                .map(CreateOrderRequest.OrderItemRequest::getProductId)
                .collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new))
                .stream().toList();

        // Merge constituent product IDs from all bundles into the lock set (sorted, deduplicated)
        java.util.TreeSet<UUID> allProductIdSet = new java.util.TreeSet<>(productIds);
        for (ProductBundle bundle : resolvedBundles.values()) {
            for (BundleItem bi : bundle.getItems()) {
                allProductIdSet.add(bi.getProduct().getId());
            }
        }
        // Merge constituent product IDs from all kit selections into the lock set
        for (CreateOrderRequest.OrderItemRequest ir : kitItemRequests) {
            if (ir.getKitSelections() != null) {
                for (CreateOrderRequest.KitSelectionRequest sel : ir.getKitSelections()) {
                    if (sel.getProductId() != null) allProductIdSet.add(sel.getProductId());
                }
            }
        }
        List<UUID> allProductIds = new ArrayList<>(allProductIdSet);

        // Each order line is keyed by (productId, variantId): the same product may appear with
        // different variants (e.g. a shirt in two sizes) as separate lines, while identical
        // product+variant pairs are merged by summing quantity.
        record LineKey(UUID productId, UUID variantId) {}
        Map<LineKey, Integer> lineQuantities = new java.util.LinkedHashMap<>();
        for (CreateOrderRequest.OrderItemRequest item : productItemRequests) {
            lineQuantities.merge(new LineKey(item.getProductId(), item.getVariantId()),
                    item.getQuantity(), Integer::sum);
        }

        // Collect variant IDs that need locks (distinct, sorted for deadlock prevention)
        List<UUID> variantIdsToLock = lineQuantities.keySet().stream()
                .map(LineKey::variantId).filter(Objects::nonNull).distinct().sorted().toList();

        String lockToken = UUID.randomUUID().toString();
        List<String> acquiredLocks = new ArrayList<>();
        List<Object[]> decrementedProducts = new ArrayList<>();     // [UUID id, int qty]
        List<Object[]> decrementedVariants = new ArrayList<>();     // [UUID id, int qty]
        List<Object[]> decrementedLocationStocks = new ArrayList<>(); // [UUID id, int qty]
        UUID savedOrderId = null; // set after order is persisted; used for loyalty point restore on failure
        String appliedCouponCode = null;  // set after per-user count is incremented; must be visible in catch blocks
        Coupon appliedCoupon = null;      // same — needed for count release on any failure path
        // [product, variant (null for product-level), prevStock, newStock]
        record PurchaseRecord(Product prod, ProductVariant var, int prevStock, int newStock) {}
        List<PurchaseRecord> purchaseRecords = new ArrayList<>();

        try {
            acquireLocks(allProductIds, lockToken, acquiredLocks);
            acquireVariantLocks(variantIdsToLock, lockToken, acquiredLocks);

            List<Product> products = productRepository.findAllById(productIds);
            if (products.size() != productIds.size()) {
                throw new ResourceNotFoundException("One or more products not found");
            }

            Map<UUID, Product> productMap = new HashMap<>();
            for (Product p : products) {
                productMap.put(p.getId(), p);
            }

            for (Product product : products) {
                // Purchasability for standalone products requires ACTIVE + purchasable only.
                // product.isListed() is intentionally NOT checked here: for products, listed=false
                // means "hidden from browse/search" but still buyable via a direct link (e.g. a
                // shared product URL). This deliberately differs from bundles/kits, which DO require
                // isListed() for purchase — see the bundle/kit resolution above.
                if (product.getStatus() != ProductStatus.ACTIVE) {
                    throw new BadRequestException("Product '" + product.getName() + "' is not available for purchase");
                }
                if (!product.isPurchasable()) {
                    throw new BadRequestException("Product '" + product.getName() + "' is not available for purchase");
                }
                requireCurrency(product.getCurrency(), currency, product.getName());
                boolean hasVariants = variantRepository.existsByProductId(product.getId());
                List<UUID> requestedVariantsForProduct = lineQuantities.keySet().stream()
                        .filter(k -> k.productId().equals(product.getId()))
                        .map(LineKey::variantId)
                        .toList();
                if (hasVariants && requestedVariantsForProduct.stream().anyMatch(Objects::isNull)) {
                    throw new BadRequestException("Product '" + product.getName() + "' has variants — specify a variantId");
                }
                if (!hasVariants && requestedVariantsForProduct.stream().anyMatch(Objects::nonNull)) {
                    throw new BadRequestException("Product '" + product.getName() + "' has no variants");
                }
            }

            // Gift cards are the usual target of stolen cards, so they need an account.
            if (guest && products.stream().anyMatch(p -> p.getProductType() == ProductType.GIFT_CARD)) {
                throw new BadRequestException("Sign in to buy gift cards");
            }

            // Gift cards are emailed, so a cart with nothing else needs no shipping rate.
            boolean shippingRequired = fulfillmentMethod == FulfillmentMethod.DELIVERY
                    && (!bundleItemRequests.isEmpty() || !kitItemRequests.isEmpty()
                    || products.stream().anyMatch(p -> p.getProductType() != ProductType.GIFT_CARD));
            ShippingRate shippingRate = shippingRequired ? checkoutShippingService.requireRate(request) : null;

            AllocationStrategy strategy = request.getAllocationStrategy() != null
                    ? request.getAllocationStrategy() : AllocationStrategy.HIGHEST_STOCK;
            Double buyerLat = request.getBuyerLatitude();
            Double buyerLng = request.getBuyerLongitude();

            List<OrderItem> orderItems = new ArrayList<>();

            for (Map.Entry<LineKey, Integer> lineEntry : lineQuantities.entrySet()) {
                UUID productId = lineEntry.getKey().productId();
                UUID variantId = lineEntry.getKey().variantId();
                int qty = lineEntry.getValue();
                Product product = productMap.get(productId);

                OrderItem item = new OrderItem();
                item.setProduct(product);
                item.setProductName(product.getName());
                item.setQuantity(qty);

                // Gift card products have no stock — skip all inventory reservation
                if (product.getProductType() == ProductType.GIFT_CARD) {
                    item.setUnitPrice(product.getPrice());
                    orderItems.add(item);
                    continue;
                }

                if (variantId != null) {
                    ProductVariant variant = variantRepository.findByIdAndProductId(variantId, productId)
                            .orElseThrow(() -> new ResourceNotFoundException("Variant not found with id: " + variantId));

                    if (!variant.isPurchasable()) {
                        throw new BadRequestException("Variant is not available for purchase");
                    }

                    int prevVariantStock = variant.getStock() != null ? variant.getStock() : 0;
                    int updated = variantRepository.decrementStock(variantId, qty);
                    if (updated == 0) {
                        if (variant.isBackorderEnabled()) {
                            item.setFulfillmentStatus(FulfillmentStatus.BACKORDERED);
                        } else if (variant.isPreorderEnabled() && variant.getProduct().getCompany().isPreordersEnabled()) {
                            item.setFulfillmentStatus(FulfillmentStatus.PREORDERED);
                        } else {
                            safeRestoreAll(decrementedProducts, decrementedVariants, decrementedLocationStocks);
                            throw new ConflictException("Insufficient stock for variant of product '" + product.getName() + "'");
                        }
                    } else {
                        decrementedVariants.add(new Object[]{variantId, qty});
                        // Only record audit/alert entries for tracked stock (non-null); untracked
                        // products (stock=null) have no stock to report.
                        if (variant.getStock() != null) {
                            purchaseRecords.add(new PurchaseRecord(product, variant, prevVariantStock, prevVariantStock - qty));
                        }
                    }

                    item.setVariant(variant);
                    item.setVariantTitle(buildVariantTitle(variant));
                    item.setVariantSku(variant.getSku());
                    item.setUnitPrice(variant.getPrice());
                } else {
                    int prevProductStock = product.getStock() != null ? product.getStock() : 0;
                    int updated = productRepository.decrementStock(product.getId(), qty);
                    if (updated == 0) {
                        if (product.isBackorderEnabled()) {
                            item.setFulfillmentStatus(FulfillmentStatus.BACKORDERED);
                        } else if (product.isPreorderEnabled() && product.getCompany().isPreordersEnabled()) {
                            item.setFulfillmentStatus(FulfillmentStatus.PREORDERED);
                        } else {
                            safeRestoreAll(decrementedProducts, decrementedVariants, decrementedLocationStocks);
                            throw new ConflictException("Insufficient stock for product '" + product.getName() + "'");
                        }
                    } else {
                        decrementedProducts.add(new Object[]{product.getId(), qty});
                        if (product.getStock() != null) {
                            purchaseRecords.add(new PurchaseRecord(product, null, prevProductStock, prevProductStock - qty));
                        }
                    }

                    item.setUnitPrice(product.getPrice());
                }

                // Location stock — skip for backordered/preordered items (no stock was reserved)
                if (item.getFulfillmentStatus() != FulfillmentStatus.BACKORDERED
                        && item.getFulfillmentStatus() != FulfillmentStatus.PREORDERED) {
                    List<AllocationService.AllocationResult> allocResults =
                            allocationService.allocate(productId, variantId, qty, strategy, buyerLat, buyerLng);

                    // Compensation ownership on allocation failure:
                    //   • AllocationService owns its OWN partial location decrements — it restores
                    //     them before returning an empty result, so they are NOT in
                    //     decrementedLocationStocks and must not be restored again here.
                    //   • This @Transactional method's rollback is the authoritative undo for the
                    //     product/variant/prior-location decrements below. safeRestoreAll is a
                    //     belt-and-suspenders restore that, because it runs in the SAME transaction,
                    //     is itself rolled back — so it can never cause net stock drift even though
                    //     the throw will also roll everything back.
                    if (allocResults.isEmpty() && hasAnyLocationStock(productId, variantId)) {
                        safeRestoreAll(decrementedProducts, decrementedVariants, decrementedLocationStocks);
                        throw new ConflictException("Insufficient location stock for product '" + product.getName() + "'");
                    }

                    for (AllocationService.AllocationResult r : allocResults) {
                        decrementedLocationStocks.add(new Object[]{r.locationStockId(), r.allocatedQty()});
                        item.addAllocation(r.locationStockId(), r.allocatedQty());
                    }

                    if (!allocResults.isEmpty()) {
                        InventoryLocation primaryLoc = allocResults.get(0).location();
                        item.setFulfillmentLocation(primaryLoc);
                        item.setFulfillmentLocationName(primaryLoc.getName());
                    }
                }

                orderItems.add(item);
            }

            // Process bundle items (inside lock block — all constituent product IDs are already locked)
            for (CreateOrderRequest.OrderItemRequest req : bundleItemRequests) {
                ProductBundle bundle = resolvedBundles.get(req.getBundleId());
                int bundleQty = req.getQuantity();

                OrderItem bundleItem = new OrderItem();
                bundleItem.setBundle(bundle);
                bundleItem.setBundleName(bundle.getName());
                bundleItem.setProduct(null);
                bundleItem.setQuantity(bundleQty);
                bundleItem.setUnitPrice(bundle.getPrice());
                bundleItem.setProductName(bundle.getName());

                // Per-bundle decrement tracking: allows restoring only this bundle's
                // constituents if we pivot to a preorder without rolling back the whole order.
                List<Object[]> bundleDecrProd = new ArrayList<>();
                List<Object[]> bundleDecrVar  = new ArrayList<>();
                boolean bundlePreordered = false;

                for (BundleItem bi : bundle.getItems()) {
                    if (bi.getProduct().getStatus() != ProductStatus.ACTIVE || !bi.getProduct().isPurchasable()) {
                        safeRestoreAll(bundleDecrProd, bundleDecrVar, Collections.emptyList());
                        safeRestoreAll(decrementedProducts, decrementedVariants, decrementedLocationStocks);
                        throw new BadRequestException("Bundle '" + bundle.getName() +
                            "' contains unavailable product '" + bi.getProduct().getName() + "'");
                    }
                    if (bi.getVariant() != null && !bi.getVariant().isPurchasable()) {
                        safeRestoreAll(bundleDecrProd, bundleDecrVar, Collections.emptyList());
                        safeRestoreAll(decrementedProducts, decrementedVariants, decrementedLocationStocks);
                        throw new BadRequestException("Bundle '" + bundle.getName() +
                            "' contains an unavailable variant of '" + bi.getProduct().getName() + "'");
                    }
                    int totalQty = bundleQty * bi.getQuantity();

                    int prevStock, updated;
                    if (bi.getVariant() != null) {
                        prevStock = bi.getVariant().getStock() != null ? bi.getVariant().getStock() : 0;
                        updated = variantRepository.decrementStock(bi.getVariant().getId(), totalQty);
                    } else {
                        prevStock = bi.getProduct().getStock() != null ? bi.getProduct().getStock() : 0;
                        updated = productRepository.decrementStock(bi.getProduct().getId(), totalQty);
                    }

                    if (updated == 0) {
                        if (bundle.isPreorderEnabled() && bundle.getCompany().isPreordersEnabled()) {
                            // Restore only this bundle's already-decremented constituents;
                            // the rest of the order remains intact.
                            safeRestoreAll(bundleDecrProd, bundleDecrVar, Collections.emptyList());
                            bundlePreordered = true;
                            break;
                        }
                        safeRestoreAll(bundleDecrProd, bundleDecrVar, Collections.emptyList());
                        safeRestoreAll(decrementedProducts, decrementedVariants, decrementedLocationStocks);
                        throw new ConflictException("Insufficient stock for bundle '" + bundle.getName() +
                                "' (product: '" + bi.getProduct().getName() + "')");
                    }

                    if (bi.getVariant() != null) {
                        bundleDecrVar.add(new Object[]{bi.getVariant().getId(), totalQty});
                    } else {
                        bundleDecrProd.add(new Object[]{bi.getProduct().getId(), totalQty});
                    }
                    // Only audit tracked stock; untracked (null) items are skipped.
                    Integer biActualStock = bi.getVariant() != null ? bi.getVariant().getStock() : bi.getProduct().getStock();
                    if (biActualStock != null) {
                        purchaseRecords.add(new PurchaseRecord(bi.getProduct(), bi.getVariant(), biActualStock, biActualStock - totalQty));
                    }
                }

                if (bundlePreordered) {
                    bundleItem.setFulfillmentStatus(FulfillmentStatus.PREORDERED);
                } else {
                    // All constituents decremented successfully — promote to global tracking
                    // so restoreItemStock / safeRestoreAll cover them on order failure.
                    decrementedProducts.addAll(bundleDecrProd);
                    decrementedVariants.addAll(bundleDecrVar);
                }

                orderItems.add(bundleItem);
            }

            // Process kit items (inside lock block — all constituent product IDs already locked)
            for (CreateOrderRequest.OrderItemRequest req : kitItemRequests) {
                ProductKit kit = resolvedKits.get(req.getKitId());
                int kitQty = req.getQuantity();
                KitPricing kitPricing = KitPricing.resolve(kit,
                        req.getKitSelections() != null ? req.getKitSelections() : List.of());

                OrderItem kitItem = new OrderItem();
                kitItem.setKit(kit);
                kitItem.setKitName(kit.getName());
                kitItem.setProduct(null);
                kitItem.setQuantity(kitQty);
                kitItem.setProductName(kit.getName());

                List<Object[]> kitDecrProd = new ArrayList<>();
                List<Object[]> kitDecrVar  = new ArrayList<>();
                List<OrderKitSelection> orderSelections = new ArrayList<>();

                for (KitPricing.Component component : kitPricing.components()) {
                    Product selProd = component.product();
                    ProductVariant selVar = component.variant();

                    int totalUnits = kitQty * component.quantity();
                    int updated;
                    if (selVar != null) {
                        updated = variantRepository.decrementStock(selVar.getId(), totalUnits);
                    } else {
                        updated = productRepository.decrementStock(selProd.getId(), totalUnits);
                    }

                    if (updated == 0) {
                        safeRestoreAll(kitDecrProd, kitDecrVar, Collections.emptyList());
                        safeRestoreAll(decrementedProducts, decrementedVariants, decrementedLocationStocks);
                        throw new ConflictException("Insufficient stock for '" + selProd.getName()
                                + "' in kit '" + kit.getName() + "'");
                    }

                    if (selVar != null) kitDecrVar.add(new Object[]{selVar.getId(), totalUnits});
                    else               kitDecrProd.add(new Object[]{selProd.getId(), totalUnits});

                    Integer actualStock = selVar != null ? selVar.getStock() : selProd.getStock();
                    if (actualStock != null) {
                        purchaseRecords.add(new PurchaseRecord(selProd, selVar, actualStock, actualStock - totalUnits));
                    }

                    String variantTitle = selVar != null ? buildVariantTitle(selVar) : null;
                    OrderKitSelection oks = new OrderKitSelection();
                    oks.setOrderItem(kitItem);
                    oks.setSlot(component.slot());
                    oks.setSlotName(component.slot().getName());
                    oks.setProduct(selProd);
                    oks.setProductName(selProd.getName());
                    oks.setVariant(selVar);
                    oks.setVariantTitle(variantTitle);
                    oks.setVariantSku(selVar != null ? selVar.getSku() : null);
                    oks.setQuantity(component.quantity());
                    oks.setUnitPrice(component.unitPrice());
                    orderSelections.add(oks);
                }

                decrementedProducts.addAll(kitDecrProd);
                decrementedVariants.addAll(kitDecrVar);

                kitItem.setUnitPrice(kitPricing.unitPrice());
                kitItem.setKitSelections(orderSelections);
                orderItems.add(kitItem);
            }

            // --- Build cart lines for the pricing engine (products + bundles).
            List<CartLine> cartLines = new ArrayList<>();
            List<OrderItem> itemsInLineOrder = new ArrayList<>();
            int lineIdx = 0;
            for (OrderItem item : orderItems) {
                if (item.getProduct() != null) {
                    BigDecimal basePrice = item.getVariant() != null
                            ? item.getVariant().getPrice()
                            : item.getProduct().getPrice();
                    cartLines.add(new CartLine(
                            lineIdx++,
                            item.getProduct().getId(),
                            item.getVariant() != null ? item.getVariant().getId() : null,
                            item.getQuantity(),
                            basePrice,
                            item.getProduct().getCompany().getId(),
                            null,
                            item.getProduct().getMarketplaceId()));
                    itemsInLineOrder.add(item);
                } else if (item.getBundle() != null) {
                    cartLines.add(new CartLine(
                            lineIdx++,
                            null,
                            null,
                            item.getQuantity(),
                            item.getUnitPrice(),
                            item.getBundle().getCompany().getId(),
                            item.getBundle().getId()));
                    itemsInLineOrder.add(item);
                } else if (item.getKit() != null) {
                    // Kit lines pass through the pricing engine as a single line at their computed price.
                    // Promotion rules do not apply to kit lines (same treatment as bundles).
                    cartLines.add(new CartLine(
                            lineIdx++,
                            null,
                            null,
                            item.getQuantity(),
                            item.getUnitPrice(),
                            item.getKit().getCompany().getId(),
                            null));
                    itemsInLineOrder.add(item);
                }
            }

            // --- Coupon pre-validation: hard-fail on existence, status, window, per-user cap.
            //     minOrderAmount is enforced by the engine against the post-promotion subtotal.
            if (request.getCouponCode() != null && !request.getCouponCode().isBlank()) {
                String code = request.getCouponCode().trim().toUpperCase();
                Coupon coupon = couponRepository.findByCodeIgnoreCase(code)
                        .orElseThrow(() -> new BadRequestException("Coupon code '" + code + "' is not valid"));

                Instant couponNow = Instant.now();
                boolean expired   = coupon.getEndDate()   != null && coupon.getEndDate().isBefore(couponNow);
                boolean notStarted = coupon.getStartDate() != null && coupon.getStartDate().isAfter(couponNow);
                if (coupon.getStatus() == DiscountStatus.DISABLED || expired || notStarted) {
                    throw new BadRequestException("Coupon '" + code + "' is not currently valid");
                }

                if (coupon.getMaxUsesPerUser() != null && guest) {
                    throw new BadRequestException("Sign in to use this coupon");
                }
                if (coupon.getMaxUsesPerUser() != null) {
                    int claimed = couponPerUserCountRepository.tryIncrementUserCount(
                            coupon.getId(), userId, coupon.getMaxUsesPerUser());
                    if (claimed == 0) {
                        throw new BadRequestException("You have already used coupon '"
                                + code + "' the maximum number of times");
                    }
                }
                appliedCouponCode = code;
                appliedCoupon = coupon;
            }

            // --- Resolve the tax destination (ship-to for DELIVERY, store state for PICKUP). The engine
            //     computes tax from this; we resolve once more here for the jurisdiction snapshot fields
            //     (shippingTaxable / taxRateId) that the pricing result doesn't carry. Same row, so the
            //     decision is consistent.
            TaxDestination taxDestination = buildTaxDestination(fulfillmentMethod, request, resolvedPickupLocation);
            ResolvedTaxRate resolvedTax = taxService.resolve(taxDestination);

            // --- Invoke the pricing engine on product lines ---
            Set<UUID> userSegmentIds = new HashSet<>(userRepository.findSegmentIdsByUserId(userId));
            CartContext ctx = new CartContext(
                    cartLines,
                    guest ? null : userId,
                    userSegmentIds,
                    currency.toUpperCase(),
                    appliedCouponCode,
                    shippingRate != null ? MoneyUtil.fromCents(shippingRate.totalCents()) : null,
                    Instant.now(),
                    taxDestination);
            // Single resolve: pass the already-resolved rate so the engine doesn't query the
            // jurisdiction table a second time and the snapshot can't drift from the charged amount.
            PricingResult pricing = pricingEngine.quote(ctx, resolvedTax);

            // If a coupon was supplied but the engine couldn't apply it (e.g. minOrderAmount not met
            // against the post-promotion subtotal), surface that as a hard error rather than silently
            // charging full price. The engine emits a warning describing why.
            if (appliedCouponCode != null && pricing.appliedCouponCode() == null) {
                String reason = pricing.warnings().stream()
                        .filter(w -> {
                            String lw = w.toLowerCase();
                            return lw.contains("coupon") || lw.contains("cart below");
                        })
                        .findFirst()
                        .orElse("Coupon '" + appliedCouponCode + "' is not applicable to this order");
                throw new BadRequestException(reason);
            }

            // Map per-line engine output back onto OrderItems (products and bundles).
            for (LineBreakdown lb : pricing.lines()) {
                OrderItem item = itemsInLineOrder.get(lb.index());
                BigDecimal basePrice = lb.unitBasePrice();
                BigDecimal perUnit = lb.quantity() > 0
                        ? lb.savings().divide(BigDecimal.valueOf(lb.quantity()), 2, RoundingMode.HALF_UP)
                        : BigDecimal.ZERO;
                item.setUnitPrice(basePrice.subtract(perUnit).max(BigDecimal.ZERO));
                item.setDiscountAmount(perUnit);
                item.setPromotionSavings(lb.savings());
                if (lb.appliedRuleIds() != null && !lb.appliedRuleIds().isEmpty()) {
                    StringBuilder csv = new StringBuilder();
                    for (UUID id : lb.appliedRuleIds()) {
                        if (id == null) continue;
                        if (csv.length() > 0) csv.append(',');
                        csv.append(id);
                    }
                    item.setAppliedRuleIdsCsv(csv.length() > 0 ? csv.toString() : null);
                }
            }

            // Allocate the items' tax across lines proportional to each line's effective total, so
            // sum(item.taxAmount) + shipping tax == order.taxAmount (last line absorbs rounding).
            long shippingCostCents = MoneyUtil.toCents(pricing.shippingAmount());
            BigDecimal itemsTax = pricing.taxAmount() == null ? BigDecimal.ZERO : pricing.taxAmount()
                    .subtract(MoneyUtil.fromCents(shippingTaxCents(
                            shippingCostCents, resolvedTax.shippingTaxable(), pricing.taxRate())))
                    .max(BigDecimal.ZERO);
            if (itemsTax.signum() > 0) {
                List<BigDecimal> taxWeights = itemsInLineOrder.stream()
                        .map(it -> it.getUnitPrice().multiply(BigDecimal.valueOf(it.getQuantity())))
                        .toList();
                List<BigDecimal> taxShares = MoneyUtil.allocateProportionally(itemsTax, taxWeights);
                for (int i = 0; i < itemsInLineOrder.size(); i++) {
                    itemsInLineOrder.get(i).setTaxAmount(taxShares.get(i));
                }
            }

            BigDecimal couponDiscountAmount = pricing.couponSavings();
            BigDecimal promotionSavings = pricing.promotionSavings();

            // --- Loyalty point redemption: pre-validate and compute discount before Stripe charge ---
            // The actual atomic deduction is deferred until after the order entity is saved (orderId needed).
            int loyaltyPointsToRedeem = request.getLoyaltyPointsToRedeem() != null
                    ? request.getLoyaltyPointsToRedeem() : 0;
            BigDecimal giftCards = pricing.lines().stream()
                    .filter(lb -> isGiftCard(itemsInLineOrder.get(lb.index())))
                    .map(LineBreakdown::effectiveLineTotal)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            boolean useStoreCredit = Boolean.TRUE.equals(request.getUseStoreCredit());
            // Otherwise expiring credit, or one seller's points, could be turned into lasting money.
            if ((loyaltyPointsToRedeem > 0 || useStoreCredit) && orderItems.stream().anyMatch(OrderServiceImpl::isGiftCard)) {
                throw new BadRequestException("Points and store credit can't be used to buy gift cards");
            }
            if (useStoreCredit && !"usd".equals(currency)) {
                throw new BadRequestException("Store credit can only be used on orders in USD");
            }
            long loyaltyDiscountCents = 0L;
            UUID loyaltyCompanyId = null;
            if (loyaltyPointsToRedeem > 0) {
                loyaltyCompanyId = resolveOrderCompanyId(orderItems);
                if (loyaltyCompanyId == null) {
                    throw new BadRequestException(
                            "Cannot redeem loyalty points: unable to identify the company for this order");
                }
                var quote = loyaltyService.getRedemptionQuote(userId, loyaltyCompanyId, loyaltyPointsToRedeem);
                if (!quote.isValid()) {
                    throw new BadRequestException("Cannot redeem loyalty points: " + quote.getInvalidReason());
                }
                loyaltyDiscountCents = quote.getDiscountCents();
                if (loyaltyDiscountCents > CheckoutTotals.loyaltyEligibleCents(loyaltyCompanyId, cartLines, pricing)) {
                    throw new BadRequestException(
                            "These points are worth more than the items they can be used on. Use fewer points.");
                }
            }

            CheckoutTotals totals = CheckoutTotals.of(pricing,
                    user.getTier() == backend.models.enums.UserTier.PREMIUM, loyaltyDiscountCents, giftCards);
            if (useStoreCredit) {
                totals = totals.payWithCredit(creditService.getSpendableCents(userId), StripeMinimum.cents(currency));
            }
            BigDecimal finalTotal = totals.finalTotal();
            long creditAppliedCents = totals.creditAppliedCents();
            long premiumDiscountCents = totals.premiumDiscountCents();

            long amountInCents = finalTotal.multiply(BigDecimal.valueOf(100))
                    .setScale(0, RoundingMode.HALF_UP)
                    .longValueExact();

            if (request.getExpectedTotalCents() != null && request.getExpectedTotalCents() != amountInCents) {
                throw new backend.exceptions.http.QuoteChangedException(amountInCents);
            }
            if (amountInCents > 0 && amountInCents < StripeMinimum.cents(currency)) {
                throw new BadRequestException("The order total is below the smallest amount we can charge ("
                        + MoneyUtil.fromCents(StripeMinimum.cents(currency)) + " " + currency.toUpperCase() + ")");
            }

            // --- Marketplace: stamp vendorId on items BEFORE cascade-save so it's persisted
            //     atomically with the order. SubOrders are wired up after the order is saved.
            boolean hasMarketplaceItems = stampVendorIds(orderItems);

            // Totals reconciliation: cross-check the charged finalTotal against the per-line arithmetic
            // including every adjustment that shaped it (coupon, loyalty, premium, shipping, tax). Any
            // drift beyond a small rounding allowance is logged so a recurring engine bug is visible in
            // operations, without failing the customer's order.
            reconcileOrderTotal(orderItems, finalTotal.add(MoneyUtil.fromCents(creditAppliedCents)), couponDiscountAmount, loyaltyDiscountCents,
                    premiumDiscountCents, pricing.shippingAmount(), pricing.taxAmount());

            Order order = new Order();
            order.setUser(user);
            order.setContactEmail(contactEmail);
            order.setTotalAmount(finalTotal);
            order.setCouponCode(pricing.appliedCouponCode());
            order.setCouponDiscountAmount(couponDiscountAmount);
            order.setPromotionSavings(promotionSavings);
            order.setCoupon(appliedCoupon);
            // Sales tax: amounts from the pricing engine (authoritative for the charge); jurisdiction
            // snapshot from the resolved rate + destination so the decision survives later rate edits.
            order.setTaxAmount(pricing.taxAmount());
            order.setTaxableAmount(pricing.taxableAmount());
            order.setTaxRate(pricing.taxRate());
            order.setTaxSource(pricing.taxSource());
            order.setShippingTaxable(resolvedTax.shippingTaxable());
            order.setTaxRateId(resolvedTax.taxRateId());
            order.setTaxCountry(TaxJurisdiction.iso2(taxDestination.country()));
            order.setTaxState(TaxJurisdiction.iso2(taxDestination.state()));
            order.setTaxPostalCode(TaxJurisdiction.postal(taxDestination.postalCode()));
            order.setCurrency(currency);
            order.setStatus(OrderStatus.RESERVED);
            order.setReservationExpiresAt(Instant.now().plus(Duration.ofMinutes(holdMinutes)));
            order.setPriorityOrder(user.getTier() == backend.models.enums.UserTier.PREMIUM);
            order.setPremiumDiscountCents(premiumDiscountCents);
            order.setCreditAppliedCents(creditAppliedCents);
            if (shippingRate != null) {
                setShippingRate(order, shippingRate);
                order.setShippingCostCents(shippingCostCents); // after free-shipping promotions
            } else if (fulfillmentMethod == FulfillmentMethod.DELIVERY) {
                order.setShippingRateId(SHIPPING_NOT_REQUIRED);
            }

            // Fulfillment method + address snapshot
            order.setFulfillmentMethod(fulfillmentMethod);
            if (fulfillmentMethod == FulfillmentMethod.DELIVERY) {
                order.setShipRecipientName(request.getShipRecipientName());
                order.setShipStreet(request.getShipStreet());
                order.setShipStreet2(request.getShipStreet2());
                order.setShipCity(request.getShipCity());
                order.setShipState(request.getShipState());
                order.setShipPostalCode(request.getShipPostalCode());
                order.setShipCountry(request.getShipCountry());
                order.setShipPhoneNumber(request.getShipPhoneNumber());
            } else {
                // Every item must be collected from its own seller: another company's
                // store is not a valid pickup point (and must not receive the order).
                UUID locationCompanyId = resolvedPickupLocation.getCompany().getId();
                boolean allFromLocationCompany = orderItems.stream()
                        .map(this::findOwningCompanyId)
                        .allMatch(locationCompanyId::equals);
                if (!allFromLocationCompany) {
                    throw new BadRequestException(
                            "The selected pickup location does not belong to the seller of every item");
                }
                order.setPickupLocation(resolvedPickupLocation);
                order.setPickupLocationName(resolvedPickupLocation.getName());
            }

            // Stamp every item with the order-level fulfillment method
            for (OrderItem item : orderItems) {
                item.setFulfillmentMethod(fulfillmentMethod);
                if (fulfillmentMethod == FulfillmentMethod.PICKUP) {
                    item.setFulfillmentLocation(resolvedPickupLocation);
                    item.setFulfillmentLocationName(resolvedPickupLocation.getName());
                }
                item.setOrder(order);
            }
            order.setItems(orderItems);

            order = orderRepository.save(order);

            savedOrderId = order.getId(); // UUID

            // Publish one ORDER activity event per line item (fire-and-forget after commit).
            for (OrderItem item : order.getItems()) {
                if (item.getProduct() == null) continue;
                UUID mkt = item.getProduct().getMarketplaceId();
                if (mkt == null) continue;
                activityEventPublisher.publish(new UserActivityEvent(
                        userId, null, item.getProduct().getId(), mkt, ActivityType.ORDER, Instant.now()));
            }

            // --- Atomically deduct loyalty points now that the order has an ID ---
            if (loyaltyPointsToRedeem > 0) {
                loyaltyService.applyRedemption(userId, loyaltyCompanyId, order.getId(), loyaltyPointsToRedeem);
                order.setLoyaltyPointsApplied(loyaltyPointsToRedeem);
                order.setLoyaltyDiscountCents(loyaltyDiscountCents);
                order = orderRepository.save(order);
            }

            if (creditAppliedCents > 0) {
                creditService.redeemCredit(userId, order.getId(), creditAppliedCents);
            }

            // --- Create per-vendor SubOrders for marketplace carts ---
            if (hasMarketplaceItems) {
                order.setMarketplaceOrder(true);
                createSubOrders(order, orderItems);
                orderRepository.save(order);
            }

            // Atomically increment coupon usedCount and record redemption
            if (appliedCoupon != null) {
                int incremented = couponRepository.tryIncrementUsedCount(appliedCoupon.getId(), Instant.now(), DiscountStatus.ACTIVE);
                if (incremented == 0) {
                    throw new ConflictException("Coupon '" + appliedCouponCode + "' is no longer valid or has reached its usage limit. Please try another.");
                }
                CouponRedemption redemption = new CouponRedemption();
                redemption.setCoupon(appliedCoupon);
                redemption.setOrder(order);
                redemption.setUser(user);
                redemption.setDiscountAmount(couponDiscountAmount);
                redemption.setRedeemedAt(Instant.now());
                ClientInfo clientInfoForCoupon = ClientRequestContext.get();
                if (clientInfoForCoupon != null && clientInfoForCoupon.ip() != null) {
                    redemption.setIp(clientInfoForCoupon.ip());
                }
                couponRedemptionRepository.save(redemption);
            }

            // Atomically increment each fired promotion rule's usedCount + write a redemption row.
            // Losers of a concurrent race (maxUses cap exhausted between quote and here) throw
            // ConflictException; the caller's catch block restores stock via safeRestoreAll.
            if (!pricing.appliedPromotions().isEmpty()) {
                Instant redeemedAt = Instant.now();
                for (AppliedPromotion ap : pricing.appliedPromotions()) {
                    int updated = promotionRuleRepository.tryIncrementUsedCount(ap.ruleId());
                    if (updated == 0) {
                        throw new ConflictException("Promotion '" + ap.name()
                                + "' has reached its usage limit. Please try again.");
                    }
                    PromotionRule ruleRef = promotionRuleRepository.getReferenceById(ap.ruleId());
                    if (ruleRef.getMaxUsesPerUser() != null) {
                        int claimed = promotionPerUserCountRepository.tryIncrementUserCount(
                                ap.ruleId(), userId, ruleRef.getMaxUsesPerUser());
                        if (claimed == 0) {
                            throw new ConflictException("Promotion '" + ap.name()
                                    + "' has reached your personal usage limit.");
                        }
                    }
                    Company funder = companyRepository.getReferenceById(ap.fundedByCompanyId());
                    PromotionRedemption redemption = new PromotionRedemption();
                    redemption.setRule(ruleRef);
                    redemption.setOrder(order);
                    redemption.setUser(user);
                    redemption.setDiscountAmount(ap.savings());
                    redemption.setFundedByCompany(funder);
                    redemption.setRedeemedAt(redeemedAt);
                    promotionRedemptionRepository.save(redemption);
                }
            }

            // Invalidate 1h hot-product demand cache for all companies in this order.
            // The next API call within the TTL will recompute from the DB (now including this order).
            orderItems.stream()
                    .filter(item -> item.getProduct() != null)
                    .map(item -> item.getProduct().getCompany().getId())
                    .distinct()
                    .forEach(cid -> cacheService.delete("demand:hot:1h:" + cid));

            // Write reservation manifest — holds stock in Redis for reservationTtlSeconds (default 15 min).
            // Released on all terminal paths: payment success, payment failure, stale-order compensation.
            writeReservation(order.getId(), decrementedProducts, decrementedVariants, decrementedLocationStocks);

            // Record PURCHASE adjustments — order is now persisted so orderId is set.
            // previousStock is captured from the in-memory entity while the lock is held: no race condition.
            List<InventoryAdjustment> purchaseAdjs = new ArrayList<>();
            for (PurchaseRecord pr : purchaseRecords) {
                InventoryAdjustment adj = new InventoryAdjustment();
                adj.setProduct(pr.prod());
                adj.setVariant(pr.var());
                adj.setDelta(pr.newStock() - pr.prevStock()); // negative (e.g. -3)
                adj.setPreviousStock(pr.prevStock());
                adj.setNewStock(pr.newStock());
                adj.setReason(AdjustmentReason.PURCHASE);
                adj.setNote("Order #" + order.getId());
                adj.setOrderId(order.getId());
                purchaseAdjs.add(adj);
            }
            adjustmentRepository.saveAll(purchaseAdjs);

            // Low stock alerts — uses data already captured in purchaseRecords (no extra queries)
            for (PurchaseRecord pr : purchaseRecords) {
                Integer threshold = pr.var() != null
                        ? pr.var().getLowStockThreshold()
                        : pr.prod().getLowStockThreshold();
                stockAlertService.checkAndAlert(
                        pr.prod().getId(), pr.prod().getName(),
                        pr.var() != null ? pr.var().getId() : null,
                        pr.var() != null ? pr.var().getSku() : null,
                        pr.newStock(), threshold);
            }

            // --- Risk / fraud evaluation. Assessment is always persisted (SHADOW + ENFORCE);
            //     ENFORCE flips the order to UNDER_REVIEW or raises a step-up exception.
            RiskAssessment persistedAssessment = runRiskAssessment(
                    user, order, userSegmentIds, pricing,
                    request.getRiskVerificationToken());
            // riskAssessmentId is a loose FK still typed Long in Order entity — not stored until entity migrates
            // order.setRiskAssessmentId(persistedAssessment.getId());
            order.setRiskDecision(persistedAssessment.getDecision());
            order.setRiskScore(persistedAssessment.getScore());
            if (order.getStatus() == OrderStatus.UNDER_REVIEW) {
                // Block path: order is parked for merchant review. Stock stays reserved until the
                // merchant decides or the review hold runs out (see expireUnpaidOrder).
                order.setReservationExpiresAt(Instant.now().plus(Duration.ofHours(reviewHoldHours)));
                Order savedForReview = orderRepository.save(order);
                recordHistory(savedForReview, OrderHistoryEventType.STATUS_CHANGED, null, "Order held for review");
                publishSseEvent(savedForReview, "Order held for review", "status_update");
                removeFromCart(savedForReview);
                OrderResponse response = toResponse(savedForReview);
                return OrderReservation.terminal(response);
            }

            // Persist the RESERVED order (with risk fields) and hand back to the caller, which
            // creates the Stripe PaymentIntent OUTSIDE this transaction so a slow external call
            // never pins this DB connection or holds the stock locks.
            order = orderRepository.save(order);
            return OrderReservation.pending(order, amountInCents, currency,
                    order.notificationEmail(), user.getFirstName());
        } catch (ConflictException | ResourceNotFoundException | BadRequestException e) {
            // appliedCoupon is set only after tryIncrementUserCount succeeds (claimed > 0).
            // If it is non-null here, the per-user counter was incremented and must be undone.
            if (appliedCoupon != null) {
                releaseCouponCountIfNeeded(appliedCoupon, userId);
            }
            throw e;
        } catch (Exception e) {
            // Same guard for unexpected failures (payment error, DB error, etc.)
            if (appliedCoupon != null) {
                releaseCouponCountIfNeeded(appliedCoupon, userId);
            }
            // Look up the persisted order so safeRestoreAll can attach compensation rows
            // (these become queryable retries instead of silent stock leaks). If the
            // order wasn't saved or the lookup itself fails, safeRestoreAll falls back
            // to a high-signal log entry.
            Order persistedOrder = null;
            if (savedOrderId != null) {
                try {
                    persistedOrder = orderRepository.findById(savedOrderId).orElse(null);
                } catch (Exception lookupEx) {
                    log.warn("Could not load order {} for compensation tagging: {}",
                            savedOrderId, lookupEx.getMessage());
                }
            }
            safeRestoreAll(persistedOrder, decrementedProducts, decrementedVariants, decrementedLocationStocks);
            if (savedOrderId != null) {
                try { loyaltyService.restoreRedeemedPoints(savedOrderId); } catch (Exception ex) {
                    log.error("Failed to restore loyalty points for order {}: {}", savedOrderId, ex.getMessage());
                }
            }
            throw e;
        } finally {
            releaseLocks(acquiredLocks, lockToken);
        }
    }

    /**
     * Result of {@link #reserveOrder}. Exactly one of the two shapes is populated:
     * <ul>
     *   <li><b>terminal</b> — {@code response} is set; the order reached its final state inside
     *       T1 (e.g. parked UNDER_REVIEW) and needs no PaymentIntent.</li>
     *   <li><b>pending</b> — {@code orderId}/{@code amountInCents}/{@code currency} are set; the
     *       caller must create a PaymentIntent and attach it via {@link #attachPaymentIntent}.</li>
     * </ul>
     */
    public record OrderReservation(OrderResponse response, Order order, long amountInCents,
                                   String currency, String email, String firstName) {
        static OrderReservation terminal(OrderResponse response) {
            return new OrderReservation(response, null, 0L, null, null, null);
        }

        static OrderReservation pending(Order order, long amountInCents, String currency,
                                        String email, String firstName) {
            return new OrderReservation(null, order, amountInCents, currency, email, firstName);
        }
    }

    /**
     * Transaction T2 of {@link #createOrder}: persists the PaymentIntent id/client-secret on the
     * already-RESERVED order. Runs after the Stripe call has returned, so no external work happens
     * inside this transaction; the receipt email is sent best-effort by the caller after commit.
     * Repeating it with the same intent changes nothing: a retried request may have got here first.
     */
    @Transactional
    public OrderResponse attachPaymentIntent(Order reserved, PaymentIntentResult paymentIntent) {
        Order order = orderRepository.findFreshForUpdate(reserved.getId()).orElse(reserved);
        if (paymentIntent.id().equals(order.getPaymentIntentId())) {
            return toResponse(order);
        }
        if (order.getStatus() != OrderStatus.RESERVED || order.getPaymentIntentId() != null) {
            throw new ConflictException("The order can no longer be paid (status: " + order.getStatus() + ")");
        }
        order.setPaymentIntentId(paymentIntent.id());
        order.setPaymentClientSecret(paymentIntent.clientSecret());
        // Persist the intent only — the receipt email is sent best-effort by the caller after this
        // transaction commits, so an email failure can never roll back the attachment.
        Order saved = orderRepository.save(order);
        removeFromCart(saved);
        publishOrderWebhookEvent(saved, WebhookEventType.ORDER_CREATED);
        return toResponse(saved);
    }

    /**
     * Called once the order can be paid or is under review, not when stock is reserved: if the
     * payment setup fails, the buyer still has their cart to try again.
     */
    private void removeFromCart(Order order) {
        if (order.getB2bQuoteId() == null && order.getUser() != null) {
            cartService.removeOrdered(order.getUser().getId(), order.getItems());
        }
    }

    /**
     * Compensation path when the payment step fails after {@link #reserveOrder} has committed:
     * marks the order FAILED and releases everything it held, all in one transaction. Does nothing
     * if the order was closed meanwhile, or if a retried request has already made it payable.
     */
    @Transactional
    public void failReservedOrder(Order reserved, String reason) {
        Order order = orderRepository.findFreshForUpdate(reserved.getId()).orElse(reserved);
        if (order.getStatus() != OrderStatus.RESERVED || order.getPaymentIntentId() != null) {
            log.info("[ORDER] Order {} was settled by another request; not failing it", order.getId());
            return;
        }
        order.setStatus(OrderStatus.FAILED);
        order.setFailureReason(truncate(reason, 500));
        order.setCompensated(true);
        // Release the unique b2b_quote_id so a transient-failure retry can legitimately create a
        // fresh order for the quote, rather than the idempotency lookup handing back this dead order
        // (no-op for non-quote orders, where b2bQuoteId is already null).
        order.setB2bQuoteId(null);
        // Likewise the Idempotency-Key: nothing was charged, so the buyer may try again with it.
        orderRequestRepository.releaseForOrder(order.getId());
        orderRepository.save(order);
        releaseHeldOrder(order, "payment setup failure");
    }

    /**
     * Gives back everything a checkout took: stock (under the product/variant locks), coupon and
     * promotion uses, and redeemed points. Runs in the caller's transaction together with the
     * status change, so it happens exactly once or not at all. Errors propagate on purpose: after a
     * failed statement PostgreSQL aborts the whole transaction, so a "failed, retry later" row could
     * never be committed anyway. The order keeps its old status and the scheduler tries again.
     */
    private void releaseHeldOrder(Order order, String context) {
        UUID orderId = order.getId();
        releaseReservation(orderId);

        java.util.TreeSet<UUID> productIds = new java.util.TreeSet<>();
        java.util.TreeSet<UUID> variantIds = new java.util.TreeSet<>();
        for (OrderItem item : order.getItems()) {
            if (item.getBundle() != null) continue; // bundle constituent locks skipped — rare path
            if (item.getProduct() != null) productIds.add(item.getProduct().getId());
            if (item.getVariant() != null) variantIds.add(item.getVariant().getId());
        }
        String lockToken = UUID.randomUUID().toString();
        List<String> locks = new ArrayList<>();
        try {
            acquireLocks(new ArrayList<>(productIds), lockToken, locks);
            acquireVariantLocks(new ArrayList<>(variantIds), lockToken, locks);
        } catch (ConflictException e) {
            // The atomic restoreStock SQL is safe without the lock; it only sharpens concurrent reads.
            log.warn("releaseHeldOrder: could not acquire all locks for order {} — proceeding", orderId);
        }
        try {
            for (OrderItem item : order.getItems()) {
                restoreItemStock(item);
                recordCancelAdjustment(item, orderId);
                recordCompensation(order, CompensationType.STOCK_RESTORE,
                        buildRestoreDetail(item) + " restored after " + context, CompensationStatus.COMPLETED);
            }
        } finally {
            releaseLocks(locks, lockToken);
        }
        releaseCouponUsage(order);
        releasePromotionUsage(order);
        loyaltyService.restoreRedeemedPoints(orderId);
        if (order.getCreditAppliedCents() > 0) {
            // The old expiry is kept, so ordering and cancelling cannot extend a credit.
            creditService.refundOrderCredit(orderId, null, Duration.ZERO);
        }
    }

    private static boolean isGiftCard(OrderItem item) {
        return item.getProduct() != null && item.getProduct().getProductType() == ProductType.GIFT_CARD;
    }

    private static String truncate(String value, int max) {
        return value != null && value.length() > max ? value.substring(0, max) : value;
    }

    @Override
    public OrderResponse getOrder(UUID orderId, UUID userId) {
        Order order = orderRepository.findByIdAndUserId(orderId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        return toResponse(order);
    }

    @Override
    @Transactional(readOnly = true)
    public OrderResponse getLatestOrder(UUID userId) {
        Order order = orderRepository.findFirstByUserIdOrderByCreatedAtDesc(userId)
                .orElseThrow(() -> new ResourceNotFoundException("No orders found"));
        return toResponse(order);
    }

    @Override
    public OrderResponse reorderOrder(UUID orderId, UUID userId) {
        // Build the request in a read-only transaction (lazy item associations are touched),
        // then create the order OUTSIDE any transaction so createOrder's own two-phase
        // boundary (and its out-of-transaction Stripe call) applies unchanged.
        CreateOrderRequest reorderRequest = self().buildReorderRequest(orderId, userId);
        return createOrder(userId, reorderRequest);
    }

    @Transactional(readOnly = true)
    public CreateOrderRequest buildReorderRequest(UUID orderId, UUID userId) {
        Order original = orderRepository.findByIdAndUserIdWithItems(orderId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found"));

        List<CreateOrderRequest.OrderItemRequest> itemRequests = original.getItems().stream()
                .filter(item -> item.getProduct() != null || item.getBundle() != null)
                .map(item -> {
                    CreateOrderRequest.OrderItemRequest req = new CreateOrderRequest.OrderItemRequest();
                    if (item.getBundle() != null) {
                        req.setBundleId(item.getBundle().getId());
                    } else {
                        req.setProductId(item.getProduct().getId());
                        if (item.getVariant() != null) {
                            req.setVariantId(item.getVariant().getId());
                        }
                    }
                    req.setQuantity(item.getQuantity());
                    return req;
                })
                .collect(Collectors.toList());

        if (itemRequests.isEmpty()) {
            throw new BadRequestException("None of the items in this order are available for re-order");
        }

        CreateOrderRequest reorderRequest = new CreateOrderRequest();
        reorderRequest.setItems(itemRequests);
        reorderRequest.setCurrency(original.getCurrency());

        return reorderRequest;
    }

    @Override
    public PagedResponse<OrderResponse> getOrders(UUID userId, OrderStatus status, int page, int size, String sort, String direction) {
        if (size > 50) size = 50;

        String sortField = (sort != null && SORTABLE_FIELDS.contains(sort)) ? sort : "createdAt";
        Sort.Direction sortDir = "asc".equalsIgnoreCase(direction) ? Sort.Direction.ASC : Sort.Direction.DESC;
        Pageable pageable = PageRequest.of(page, size, Sort.by(sortDir, sortField));

        if (status != null) {
            return new PagedResponse<>(
                    orderRepository.findAllByUserIdAndStatus(userId, status, pageable).map(this::toResponse)
            );
        }
        return new PagedResponse<>(
                orderRepository.findAllByUserId(userId, pageable).map(this::toResponse)
        );
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderStatusHistoryResponse> getOrderHistory(UUID orderId, UUID userId) {
        orderRepository.findByIdAndUserId(orderId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        return orderStatusHistoryRepository.findAllByOrderIdOrderByOccurredAtAsc(orderId)
                .stream()
                .map(h -> new OrderStatusHistoryResponse(
                        h.getId(),
                        h.getEventType().name(),
                        h.getStatus() != null ? h.getStatus().name() : null,
                        h.getOccurredAt(),
                        h.getActorId(),
                        h.getNote()))
                .toList();
    }

    /**
     * Customer-initiated cancellation, allowed until the order ships. The payment is settled with
     * Stripe first, outside any transaction: an unpaid intent is voided so it can no longer be
     * charged, and one that was collected before its webhook arrived is refunded.
     */
    @Override
    public OrderResponse cancelOrder(UUID orderId, UUID userId) {
        OrderPaymentView view = orderRepository.findPaymentViewByIdAndUserId(orderId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        boolean collected = releasePaymentForCancellation(view);
        Cancellation<OrderResponse> result = self().cancelSettledOrder(view, collected,
                backend.models.enums.CancellationReason.CUSTOMER_REQUEST, userId, this::toResponse);
        runQueuedRefund(result.refund());
        return result.response();
    }

    @Override
    public CompanyOrderResponse cancelOrderByCompany(UUID companyId, UUID orderId, UUID ownerId) {
        OrderPaymentView view = self().authorizeCompanyCancel(companyId, orderId, ownerId);
        boolean collected = releasePaymentForCancellation(view);
        Cancellation<CompanyOrderResponse> result = self().cancelSettledOrder(view, collected,
                backend.models.enums.CancellationReason.MERCHANT_CANCELLED, ownerId,
                order -> toCompanyOrderResponse(order, companyId));
        runQueuedRefund(result.refund());
        return result.response();
    }

    /** Must pass before Stripe is touched: a merchant may only cancel an order it owns in full. */
    @Transactional(readOnly = true)
    public OrderPaymentView authorizeCompanyCancel(UUID companyId, UUID orderId, UUID ownerId) {
        companyAccessService.require(companyId, ownerId, CompanyCapability.FULFILL_ORDERS);
        Order order = orderRepository.findByIdAndProductCompanyId(orderId, companyId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        // Cancellation refunds the entire payment and restocks every line, so allowing it on a
        // mixed-vendor marketplace order would let one company void another vendor's items. Mirrors
        // the exclusivity guard already applied to returns and risk-review.
        requireExclusiveCompanyOrder(order, orderId, companyId);
        return new OrderPaymentView(order.getId(), order.getStatus(), order.getPaymentIntentId());
    }

    /** Result of a cancellation: the mapped response and, if money is owed back, its refund row. */
    public record Cancellation<T>(T response, OrderCompensation refund) {}

    /** @return true when Stripe had already collected the money and it must be refunded. */
    private boolean releasePaymentForCancellation(OrderPaymentView view) {
        if (view.status() != OrderStatus.RESERVED) return false;
        IntentOutcome outcome = releasePaymentIntent(view.paymentIntentId());
        if (outcome.state() == IntentState.PROCESSING) {
            throw new ConflictException("Your payment is still being processed. Please try again in a few minutes.");
        }
        return outcome.state() == IntentState.COLLECTED;
    }

    @Transactional
    @RetryOnConcurrency
    public <T> Cancellation<T> cancelSettledOrder(OrderPaymentView view, boolean collected,
                                                  backend.models.enums.CancellationReason reason, UUID actorId,
                                                  java.util.function.Function<Order, T> mapper) {
        Order order = lockOrder(view.id());
        requireSameIntent(order, view.paymentIntentId());
        OrderCompensation refund = doCancelOrder(order, reason, actorId, collected);
        return new Cancellation<>(mapper.apply(orderRepository.save(order)), refund);
    }

    /**
     * Applies all cancellation side-effects to {@code order} in place. Makes no Stripe call: when
     * money is owed back it commits a PENDING refund row for the caller to run after commit (the
     * scheduler retries it if that fails). Does not save the order.
     *
     * @param collected the order is RESERVED here but Stripe has already collected the payment
     */
    private OrderCompensation doCancelOrder(Order order, backend.models.enums.CancellationReason reason,
                                            UUID actorId, boolean collected) {
        // Explicit positive list — we never want to silently start accepting cancellation
        // for a newly added intermediate status (PARTIALLY_FULFILLED, UNDER_REVIEW, etc).
        // Anything not in this set must throw, even if it gets added later.
        OrderStatus preStatus = order.getStatus();
        switch (preStatus) {
            case RESERVED, PAID, PACKED, UNDER_REVIEW -> { /* allowed */ }
            default -> throw new ConflictException(
                    "Orders can only be cancelled before they are shipped (status: " + preStatus + ")");
        }

        if (order.getItems().stream().anyMatch(OrderServiceImpl::isGiftCard)) {
            giftCardService.voidForCancelledOrder(order.getId());
        }

        order.setStatus(OrderStatus.CANCELLED);
        order.setCancelledAt(Instant.now());
        order.setCancellationReason(reason);
        order.setCompensated(true);

        OrderCompensation refund = null;
        String intentId = order.getPaymentIntentId();
        if (intentId != null) {
            if (preStatus == OrderStatus.PAID || preStatus == OrderStatus.PACKED) {
                long leftToRefund = MoneyUtil.toCents(order.getTotalAmount()) - order.getRefundedAmountCents();
                if (leftToRefund > 0) {
                    refund = queueRefund(order, leftToRefund);
                    if (order.getRefundedAmountCents() > 0) refund.setRefundKey("cancel");
                }
            } else if (collected) {
                refund = queueRefund(order, null);
            } else {
                recordCompensation(order, CompensationType.PAYMENT_CANCEL,
                        "Cancelled payment intent: " + intentId, CompensationStatus.COMPLETED);
            }
        }

        releaseHeldOrder(order, "order cancellation");
        for (OrderItem item : order.getItems()) {
            item.setFulfillmentStatus(FulfillmentStatus.CANCELLED);
        }

        // Publish after the enclosing @Transactional commits — publisher registers an afterCommit hook
        fulfillmentEventPublisher.publish(new OrderFulfillmentEvent.Cancelled(
                order.getId(), order.getUser().getId(), reason, order.getCancelledAt()));
        publishOrderWebhookEvent(order, WebhookEventType.ORDER_CANCELLED);

        recordHistory(order, OrderHistoryEventType.STATUS_CHANGED, actorId, reason.name());
        publishSseEvent(order, reason.name(), "status_update");
        return refund;
    }

    // -------------------------------------------------------------------------
    // Payment settlement — keeps the Stripe charge, order status and stock in step
    // -------------------------------------------------------------------------

    private enum IntentState {
        /** Voided (or never created): it can no longer be charged, so stock may be released. */
        RELEASED,
        /** The customer has been charged. */
        COLLECTED,
        /** Stripe has not decided yet; the order must keep its stock. */
        PROCESSING
    }

    private record IntentOutcome(IntentState state, PaymentIntentResult intent) {}

    /**
     * Voids an unpaid intent, or reports why it cannot be voided. Never call inside a transaction.
     * Throws when Stripe cannot be reached: releasing stock while the intent might still be payable
     * is exactly what must not happen.
     */
    private IntentOutcome releasePaymentIntent(String paymentIntentId) {
        if (paymentIntentId == null || paymentIntentId.isBlank()) {
            return new IntentOutcome(IntentState.RELEASED, null);
        }
        try {
            return new IntentOutcome(IntentState.RELEASED, paymentService.cancelPaymentIntent(paymentIntentId));
        } catch (RuntimeException e) {
            PaymentIntentResult intent = paymentService.retrievePaymentIntent(paymentIntentId);
            return switch (intent.status()) {
                case "canceled" -> new IntentOutcome(IntentState.RELEASED, intent);
                case "succeeded" -> new IntentOutcome(IntentState.COLLECTED, intent);
                case "processing" -> new IntentOutcome(IntentState.PROCESSING, intent);
                default -> throw e;
            };
        }
    }

    private Order lockOrder(UUID orderId) {
        return orderRepository.findFreshForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
    }

    /** An intent attached since we asked Stripe has not been settled, so the caller must start over. */
    private static void requireSameIntent(Order order, String settledIntentId) {
        if (!Objects.equals(order.getPaymentIntentId(), settledIntentId)) {
            throw new ConflictException("The order's payment changed. Please try again.");
        }
    }

    /** Commits the debt with the status change; {@link #runQueuedRefund} pays it after commit. */
    private OrderCompensation queueRefund(Order order, Long amountCents) {
        String intentId = order.getPaymentIntentId();
        return recordCompensation(order, CompensationType.PAYMENT_REFUND,
                amountCents != null
                        ? "REFUND_PARTIAL:" + intentId + ":CENTS:" + amountCents
                        : "Full refund of payment intent: " + intentId,
                CompensationStatus.PENDING);
    }

    private void runQueuedRefund(OrderCompensation refund) {
        if (refund == null) return;
        try {
            self().retryCompensation(refund);
        } catch (Exception e) {
            log.warn("[REFUND] Refund row {} not completed yet; the scheduler will retry: {}",
                    refund.getId(), e.getMessage());
        }
    }

    /**
     * Records a collected payment. The amount and currency come from Stripe, not from the event, and
     * must match the order. Safe to repeat: the order row is locked and only RESERVED moves to PAID.
     */
    @Override
    public void handlePaymentSuccess(String paymentIntentId) {
        UUID orderId = orderRepository.findIdByPaymentIntentId(paymentIntentId).orElse(null);
        if (orderId == null) return; // e.g. a subscription invoice's intent
        PaymentIntentResult intent = paymentService.retrievePaymentIntent(paymentIntentId);
        if (!"succeeded".equals(intent.status())) {
            log.warn("payment_intent.succeeded for order {} but Stripe reports {} for {} — ignoring",
                    orderId, intent.status(), paymentIntentId);
            return;
        }
        runQueuedRefund(self().recordCollectedPayment(orderId, intent));
    }

    /**
     * Applies a payment Stripe has collected.
     *
     * @return a refund row to run after commit when the payment cannot be honoured, else null
     */
    @Transactional
    @RetryOnConcurrency
    public OrderCompensation recordCollectedPayment(UUID orderId, PaymentIntentResult intent) {
        Order order = lockOrder(orderId);
        requireSameIntent(order, intent.id());
        switch (order.getStatus()) {
            case RESERVED -> {
                long expectedCents = MoneyUtil.toCents(order.getTotalAmount());
                if (intent.amountInCents() != expectedCents
                        || !order.getCurrency().equalsIgnoreCase(intent.currency())) {
                    log.error("[PAYMENT-MISMATCH] Order {} expects {} {} but paymentIntentId={} collected {} {} — refunding",
                            orderId, expectedCents, order.getCurrency(), intent.id(),
                            intent.amountInCents(), intent.currency());
                    failUnpaidOrder(order, backend.models.enums.CancellationReason.PAYMENT_FAILED,
                            "Payment amount did not match the order total", "payment mismatch");
                    return queueRefund(order, null);
                }
                markPaid(order);
                return null;
            }
            case FAILED, CANCELLED, UNDER_REVIEW -> {
                // The customer paid for an order we will not fulfil. One refund per order: a
                // cancellation may already have queued it, or this may be a redelivery.
                if (compensationRepository.existsByOrderIdAndType(orderId, CompensationType.PAYMENT_REFUND)) {
                    return null;
                }
                log.warn("[ORPHAN-PAYMENT] Order {} is {} but paymentIntentId={} was collected — refunding",
                        orderId, order.getStatus(), intent.id());
                return queueRefund(order, null);
            }
            default -> {
                log.debug("Payment already recorded for order {} (status {})", orderId, order.getStatus());
                return null;
            }
        }
    }

    private void markPaid(Order order) {
        order.setStatus(OrderStatus.PAID);
        order.setPaidAt(Instant.now());
        orderRepository.save(order);
        // Committed with the payment, so it can be neither lost nor sent twice.
        orderEmailRepository.enqueue(order.getId(), OrderEmail.RECEIPT, Instant.now());
        publishOrderWebhookEvent(order, WebhookEventType.ORDER_PAID);
        recordHistory(order, OrderHistoryEventType.STATUS_CHANGED, null, "Payment confirmed");
        publishSseEvent(order, "Payment confirmed", "status_update");
        eventPublisher.publishEvent(new GiftCardIssueRequestedEvent(order.getId()));
        releaseReservation(order.getId());
        if (order.isMarketplaceOrder()) {
            recordSubOrderCommission(order);
        }
        if (order.getUser().isGuest()) return; // no points or marketing without an account
        try {
            UUID companyId = resolveOrderCompanyId(order.getItems());
            loyaltyService.recordOrderEarn(order, companyId);
            if (workflowEnrollmentService != null && companyId != null) {
                long paidCount = orderRepository.countByUserIdAndProductCompanyIdAndStatus(
                        order.getUser().getId(), companyId, OrderStatus.PAID);
                if (paidCount == 1) {
                    final UUID wfCompanyId = companyId;
                    final UUID wfUserId = order.getUser().getId();
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            try {
                                workflowEnrollmentService.enrol(
                                        backend.models.enums.WorkflowTrigger.FIRST_ORDER_PLACED,
                                        wfCompanyId, wfUserId);
                            } catch (Exception e) {
                                log.error("[WORKFLOW] FIRST_ORDER_PLACED enrol failed order={}", order.getId(), e);
                            }
                        }
                    });
                }
            }
        } catch (Exception e) {
            log.error("[LOYALTY] Failed to record earn for order {}: {}", order.getId(), e.getMessage());
        }
    }

    /**
     * A declined attempt. The same intent can still be paid with another card, so the order keeps
     * its stock until the hold expires; releasing it here would let the buyer pay for a dead order.
     */
    @Override
    @Transactional
    @RetryOnConcurrency
    public void handlePaymentFailure(String paymentIntentId) {
        UUID orderId = orderRepository.findIdByPaymentIntentId(paymentIntentId).orElse(null);
        if (orderId == null) return;
        Order order = lockOrder(orderId);
        if (order.getStatus() != OrderStatus.RESERVED) {
            log.info("payment_intent.payment_failed ignored — order {} is {}", orderId, order.getStatus());
            return;
        }
        // Feeds the failed-payment velocity signal.
        recordFailedPaymentAttempt(order, paymentIntentId, "Payment failed via webhook");
        recordHistory(order, OrderHistoryEventType.NOTE, null, "Payment attempt failed");
    }

    /**
     * Records a payment whose webhook never arrived. Changes nothing unless Stripe reports it as
     * collected. Called by {@link OrderCompensationScheduler}, outside any transaction.
     */
    public void reconcilePayment(OrderPaymentView view) {
        PaymentIntentResult intent = paymentService.retrievePaymentIntent(view.paymentIntentId());
        if ("succeeded".equals(intent.status())) {
            log.warn("[RECONCILE] Order {} was paid but its webhook never arrived", view.id());
            runQueuedRefund(self().recordCollectedPayment(view.id(), intent));
        }
    }

    /**
     * Closes an order whose hold has run out. Stripe decides: voided means the stock is released,
     * already collected means the order is honoured as paid, still processing means try again on
     * the next run. Called by {@link OrderCompensationScheduler}, outside any transaction.
     */
    public void expireUnpaidOrder(UUID orderId) {
        // Checked again here: a merchant may have approved the order since the scheduler listed it,
        // which gives it a new intent and a new deadline.
        OrderPaymentView view = orderRepository.findExpiredHold(orderId, Instant.now()).orElse(null);
        if (view == null) return;
        IntentOutcome outcome = releasePaymentIntent(view.paymentIntentId());
        switch (outcome.state()) {
            case PROCESSING -> log.info("Order {} hold expired but its payment is still processing", orderId);
            case COLLECTED -> {
                runQueuedRefund(self().recordCollectedPayment(orderId, outcome.intent()));
                if (view.status() != OrderStatus.RESERVED) {
                    self().releaseExpiredOrder(orderId, view.paymentIntentId());
                }
            }
            case RELEASED -> self().releaseExpiredOrder(orderId, view.paymentIntentId());
        }
    }

    @Transactional
    @RetryOnConcurrency
    public void releaseExpiredOrder(UUID orderId, String settledIntentId) {
        Order order = lockOrder(orderId);
        if (order.isCompensated()) return;
        requireSameIntent(order, settledIntentId);
        switch (order.getStatus()) {
            case RESERVED -> {
                failUnpaidOrder(order, backend.models.enums.CancellationReason.STALE_TIMEOUT,
                        "Payment was not completed in time", "expired hold");
                publishReservationExpired(order);
            }
            case UNDER_REVIEW -> {
                failUnpaidOrder(order, backend.models.enums.CancellationReason.STALE_TIMEOUT,
                        "Review was not completed in time", "expired review");
                riskReviewRepository.findByOrderId(orderId).ifPresent(review -> {
                    review.setStatus(RiskReviewStatus.REJECTED);
                    review.setDecidedAt(Instant.now());
                    review.setMerchantNote("Expired without a decision");
                    riskReviewRepository.save(review);
                });
            }
            case FAILED -> { // legacy rows that failed before their stock was released
                order.setCompensated(true);
                releaseHeldOrder(order, "failed order");
                orderRepository.save(order);
            }
            default -> { /* paid or closed since the scan */ }
        }
    }

    private void failUnpaidOrder(Order order, backend.models.enums.CancellationReason reason,
                                 String failureReason, String context) {
        order.setStatus(OrderStatus.FAILED);
        order.setFailureReason(failureReason);
        order.setCancelledAt(Instant.now());
        order.setCancellationReason(reason);
        order.setCompensated(true);
        releaseHeldOrder(order, context);
        orderRepository.save(order);
        recordHistory(order, OrderHistoryEventType.STATUS_CHANGED, null, failureReason);
        publishSseEvent(order, failureReason, "status_update");
    }

    /** Feeds the abandoned-checkout reminder. */
    private void publishReservationExpired(Order order) {
        User user = order.getUser();
        if (eventPublisher == null || user == null || user.isGuest()) return;
        List<OrderReservationExpiredEvent.AbandonedItemData> itemData = order.getItems().stream()
                .map(i -> new OrderReservationExpiredEvent.AbandonedItemData(
                        i.getProduct() != null ? i.getProduct().getId() : null,
                        i.getProductName(),
                        i.getProduct() != null ? i.getProduct().getThumbnailUrl() : null,
                        i.getUnitPrice()))
                .toList();
        eventPublisher.publishEvent(new OrderReservationExpiredEvent(
                order.getId(), user.getId(), user.getEmail(), user.getFirstName(), itemData));
    }

    /**
     * Retries a single previously failed compensation record. Called by the scheduler
     * to ensure eventual consistency on items that failed their first compensation attempt.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void retryCompensation(OrderCompensation compensation) {
        if (compensationRepository.claimForRetry(compensation.getId()) == 0) {
            log.debug("Compensation {} already claimed by another worker — skipping", compensation.getId());
            return;
        }
        compensation.setAttempts(compensation.getAttempts() + 1);

        try {
            switch (compensation.getType()) {
                case STOCK_RESTORE -> {
                    // Fail closed: if a concrete restore target cannot be parsed from the detail
                    // string (malformed, or a multi-component [BUNDLE:]/[KIT:] line that the
                    // string format cannot reconstruct), throw so the row stays FAILED and visible
                    // rather than being silently marked COMPLETED without restoring any inventory.
                    String detail = compensation.getDetail();
                    int quantity = extractQuantityFromDetail(detail);
                    if (detail != null && detail.startsWith("[LOC:")) {
                        UUID locationStockId = extractLocationStockIdFromDetail(detail);
                        if (locationStockId == null || quantity <= 0) {
                            throw new IllegalStateException("Unparseable location stock-restore detail: " + detail);
                        }
                        locationStockRepository.restoreStock(locationStockId, quantity);
                    } else if (detail != null && detail.startsWith("[VARIANT]")) {
                        UUID variantId = extractVariantIdFromDetail(detail);
                        if (variantId == null || quantity <= 0) {
                            throw new IllegalStateException("Unparseable variant stock-restore detail: " + detail);
                        }
                        variantRepository.restoreStock(variantId, quantity);
                    } else if (detail != null && (detail.startsWith("[BUNDLE:") || detail.startsWith("[KIT:"))) {
                        throw new IllegalStateException(
                                "Cannot reconstruct multi-component stock-restore from detail: " + detail);
                    } else {
                        UUID productId = extractProductIdFromDetail(detail);
                        if (productId == null || quantity <= 0) {
                            throw new IllegalStateException("Unparseable product stock-restore detail: " + detail);
                        }
                        productRepository.restoreStock(productId, quantity);
                    }
                }
                case PAYMENT_CANCEL -> {
                    String intentId = extractIntentIdFromDetail(compensation.getDetail());
                    if (intentId == null) {
                        throw new IllegalStateException("No payment intent id in detail: " + compensation.getDetail());
                    }
                    paymentService.cancelPaymentIntent(intentId);
                }
                case PAYMENT_REFUND -> {
                    String detail = compensation.getDetail();
                    String intentId = extractIntentIdFromDetail(detail);
                    Long centsToRefund = extractRefundCentsFromDetail(detail);
                    if (intentId == null) {
                        throw new IllegalStateException("No payment intent id in detail: " + detail);
                    }
                    if (compensation.getRefundKey() != null) {
                        paymentService.refundPayment(intentId, centsToRefund, compensation.getRefundKey());
                    } else {
                        paymentService.refundPayment(intentId, centsToRefund);
                    }
                }
            }
            compensation.setStatus(CompensationStatus.COMPLETED);
            compensation.setCompletedAt(Instant.now());
            compensation.setErrorMessage(null);
        } catch (Exception e) {
            log.error("Compensation retry failed for id={} type={}: {}",
                    compensation.getId(), compensation.getType(), e.getMessage());
            // Reset from CLAIMED back to FAILED so the row is re-scanned on the next pass
            // (until MAX attempts) instead of being stranded in the transient CLAIMED state.
            compensation.setStatus(CompensationStatus.FAILED);
            compensation.setErrorMessage(truncate(e.getMessage(), 500));
            if (compensation.getType() == CompensationType.PAYMENT_REFUND
                    && compensation.getAttempts() >= MAX_COMPENSATION_ATTEMPTS) {
                log.error("[REFUND-STUCK] Refund row {} gave up after {} attempts — refund manually: {}",
                        compensation.getId(), compensation.getAttempts(), compensation.getDetail());
            }
        }

        compensationRepository.save(compensation);
    }

    private void scheduleStockCompensation(Order order, List<Object[]> decrementedProducts,
                                            List<Object[]> decrementedVariants, List<Object[]> decrementedLocationStocks) {
        for (Object[] entry : decrementedProducts) {
            UUID id = (UUID) entry[0]; int qty = (int) entry[1];
            try {
                productRepository.restoreStock(id, qty);
                recordCompensation(order, CompensationType.STOCK_RESTORE,
                        "Restored " + qty + " units for product " + id, CompensationStatus.COMPLETED);
            } catch (Exception e) {
                log.error("Inline stock compensation failed for product {} on order {}: {}",
                        id, order.getId(), e.getMessage());
                recordCompensation(order, CompensationType.STOCK_RESTORE,
                        "Restore " + qty + " units for product " + id, CompensationStatus.FAILED, e.getMessage());
            }
        }
        for (Object[] entry : decrementedVariants) {
            UUID id = (UUID) entry[0]; int qty = (int) entry[1];
            try {
                variantRepository.restoreStock(id, qty);
                recordCompensation(order, CompensationType.STOCK_RESTORE,
                        "[VARIANT] Restored " + qty + " units for variant " + id, CompensationStatus.COMPLETED);
            } catch (Exception e) {
                log.error("Inline stock compensation failed for variant {} on order {}: {}",
                        id, order.getId(), e.getMessage());
                recordCompensation(order, CompensationType.STOCK_RESTORE,
                        "[VARIANT] Restore " + qty + " units for variant " + id, CompensationStatus.FAILED, e.getMessage());
            }
        }
        for (Object[] entry : decrementedLocationStocks) {
            UUID id = (UUID) entry[0]; int qty = (int) entry[1];
            try {
                locationStockRepository.restoreStock(id, qty);
                recordCompensation(order, CompensationType.STOCK_RESTORE,
                        "[LOC:" + id + "] Restored " + qty + " units", CompensationStatus.COMPLETED);
            } catch (Exception e) {
                log.error("Inline location stock compensation failed for locationStockId {} on order {}: {}",
                        id, order.getId(), e.getMessage());
                recordCompensation(order, CompensationType.STOCK_RESTORE,
                        "[LOC:" + id + "] Restore " + qty + " units", CompensationStatus.FAILED, e.getMessage());
            }
        }
    }

    /**
     * Writes a Redis reservation manifest for the given order.
     * Key: "reserve:order:{orderId}", TTL = reservationTtlSeconds.
     * Non-critical: failures are logged and swallowed so checkout is not blocked.
     */
    private void writeReservation(UUID orderId,
                                   List<Object[]> products,
                                   List<Object[]> variants,
                                   List<Object[]> locationStocks) {
        try {
            StringBuilder sb = new StringBuilder("{\"p\":{");
            appendReservationEntries(sb, products);
            sb.append("},\"v\":{");
            appendReservationEntries(sb, variants);
            sb.append("},\"ls\":{");
            appendReservationEntries(sb, locationStocks);
            sb.append("}}");
            cacheService.set("reserve:order:" + orderId, sb.toString(), reservationTtlSeconds);
        } catch (Exception e) {
            log.warn("[RESERVE] Failed to write reservation for order {}: {}", orderId, e.getMessage());
        }
    }

    private static void appendReservationEntries(StringBuilder sb, List<Object[]> entries) {
        boolean first = true;
        for (Object[] e : entries) {
            if (!first) sb.append(',');
            sb.append('"').append(e[0]).append("\":").append(e[1]);
            first = false;
        }
    }

    /**
     * Deletes the Redis reservation manifest for this order.
     * Idempotent: safe to call even if the key has already expired or was never written.
     */
    private void releaseCouponUsage(Order order) {
        Coupon coupon = order.getCoupon();
        if (coupon == null) return;
        // Reverse the global usedCount bumped in reserveOrder so a cancelled/failed checkout does
        // not permanently consume the coupon's maxUses inventory.
        try {
            couponRepository.decrementUsedCount(coupon.getId());
        } catch (Exception e) {
            log.error("Failed to release global coupon usage for order {}: {}", order.getId(), e.getMessage());
        }
        if (coupon.getMaxUsesPerUser() != null && order.getUser() != null) {
            try {
                couponPerUserCountRepository.decrementUserCount(coupon.getId(), order.getUser().getId());
            } catch (Exception e) {
                log.error("Failed to release per-user coupon usage for order {}: {}", order.getId(), e.getMessage());
            }
        }
    }

    /**
     * Reverses the global and per-user promotion usage counters incremented in {@code reserveOrder}
     * for a cancelled/failed order, using the order's PromotionRedemption rows as the source of
     * truth. Each step is guarded so a single failure does not block the rest of the cleanup.
     */
    private void releasePromotionUsage(Order order) {
        for (PromotionRedemption pr : promotionRedemptionRepository.findAllByOrderId(order.getId())) {
            PromotionRule rule = pr.getRule();
            if (rule == null) continue;
            UUID ruleId = rule.getId();
            try {
                promotionRuleRepository.decrementUsedCount(ruleId);
            } catch (Exception e) {
                log.error("Failed to release global promotion usage for rule {} on order {}: {}",
                        ruleId, order.getId(), e.getMessage());
            }
            if (rule.getMaxUsesPerUser() != null && order.getUser() != null) {
                try {
                    promotionPerUserCountRepository.decrementUserCount(ruleId, order.getUser().getId());
                } catch (Exception e) {
                    log.error("Failed to release per-user promotion usage for rule {} on order {}: {}",
                            ruleId, order.getId(), e.getMessage());
                }
            }
        }
    }

    /**
     * Decrements the per-user coupon usage counter that was incremented during
     * order creation. Called in the {@code createOrder} catch blocks so a failed
     * order does not permanently consume one of the user's allowed coupon uses.
     *
     * <p>Only acts when the coupon has a per-user cap ({@code maxUsesPerUser != null})
     * — unlimited coupons don't have a counter to undo.
     */
    private void releaseCouponCountIfNeeded(Coupon coupon, UUID userId) {
        if (coupon != null && coupon.getMaxUsesPerUser() != null) {
            try {
                couponPerUserCountRepository.decrementUserCount(coupon.getId(), userId);
            } catch (Exception e) {
                log.error("[COUPON] Failed to release per-user count for user {} coupon {}: {}",
                        userId, coupon.getId(), e.getMessage());
            }
        }
    }

    private void releaseReservation(UUID orderId) {
        try {
            cacheService.delete("reserve:order:" + orderId);
        } catch (Exception e) {
            log.warn("[RESERVE] Failed to release reservation for order {}: {}", orderId, e.getMessage());
        }
    }

    /**
     * Emergency stock restore used by the order-creation catch block. We CANNOT propagate
     * the restore failure (the caller will rethrow the original exception, and a thrown
     * exception here would shadow it), but we MUST NOT lose the audit trail either — a
     * silently-dropped restore permanently leaks inventory. Strategy:
     *   - keep going on individual failures so as much stock is restored as possible
     *   - if a savedOrderId is available, persist an OrderCompensation row tagged
     *     {@link CompensationStatus#FAILED} so the existing retry/compensation tooling
     *     (see {@link #retryCompensation}) can pick it up later
     *   - otherwise (the order was never persisted), emit a high-cardinality ERROR log
     *     that an operator can grep for during reconciliation
     */
    private void safeRestoreAll(List<Object[]> decrementedProducts, List<Object[]> decrementedVariants,
                                List<Object[]> decrementedLocationStocks) {
        Order orphan = null;
        // The order may have been saved before the exception (savedOrderId is set at
        // line ~695); look it up so we can attach compensation rows. If lookup itself
        // fails, fall back to logs.
        // We accept a `null` order — the compensation helper guards against that case.
        safeRestoreAll(orphan, decrementedProducts, decrementedVariants, decrementedLocationStocks);
    }

    private void safeRestoreAll(Order order,
                                List<Object[]> decrementedProducts,
                                List<Object[]> decrementedVariants,
                                List<Object[]> decrementedLocationStocks) {
        for (Object[] entry : decrementedProducts) {
            UUID id = (UUID) entry[0]; int qty = (int) entry[1];
            restoreOneSafe(order, "product " + id, qty,
                    () -> productRepository.restoreStock(id, qty));
        }
        for (Object[] entry : decrementedVariants) {
            UUID id = (UUID) entry[0]; int qty = (int) entry[1];
            restoreOneSafe(order, "[VARIANT] variant " + id, qty,
                    () -> variantRepository.restoreStock(id, qty));
        }
        for (Object[] entry : decrementedLocationStocks) {
            UUID id = (UUID) entry[0]; int qty = (int) entry[1];
            restoreOneSafe(order, "[LOC] locationStock " + id, qty,
                    () -> locationStockRepository.restoreStock(id, qty));
        }
    }

    private void restoreOneSafe(Order order, String subjectDescription, int qty, Runnable restore) {
        try {
            restore.run();
            if (order != null) {
                recordCompensation(order, CompensationType.STOCK_RESTORE,
                        "Restored " + qty + " units for " + subjectDescription,
                        CompensationStatus.COMPLETED);
            }
        } catch (Exception e) {
            // Persist the failure rather than swallowing — if the order exists, the
            // compensation row makes it queryable and retry-able. If not, log loudly
            // with enough context for a human to reconcile.
            if (order != null) {
                try {
                    recordCompensation(order, CompensationType.STOCK_RESTORE,
                            "Restore " + qty + " units for " + subjectDescription,
                            CompensationStatus.FAILED, e.getMessage());
                } catch (Exception persistEx) {
                    log.error("[STOCK-LEAK] Order={} failed to restore {} units for {} AND failed to record compensation: restore={} record={}",
                            order.getId(), qty, subjectDescription, e.getMessage(), persistEx.getMessage());
                }
            } else {
                log.error("[STOCK-LEAK] Pre-save order failed to restore {} units for {}: {}",
                        qty, subjectDescription, e.getMessage());
            }
        }
    }

    private boolean hasAnyLocationStock(UUID productId, UUID variantId) {
        List<LocationStock> check = (variantId != null)
                ? locationStockRepository.findTopByVariantStockDesc(productId, variantId, PageRequest.of(0, 1))
                : locationStockRepository.findTopByProductStockDesc(productId, PageRequest.of(0, 1));
        return !check.isEmpty();
    }

    private void restoreItemStock(OrderItem item) {
        if (item.getFulfillmentStatus() == FulfillmentStatus.BACKORDERED
                || item.getFulfillmentStatus() == FulfillmentStatus.PREORDERED) return;  // no stock was decremented — nothing to restore

        if (item.getBundle() != null) {
            // Restore each constituent product's stock (no location stock for bundle items)
            for (BundleItem bi : item.getBundle().getItems()) {
                int totalQty = item.getQuantity() * bi.getQuantity();
                if (bi.getVariant() != null) {
                    variantRepository.restoreStock(bi.getVariant().getId(), totalQty);
                } else {
                    productRepository.restoreStock(bi.getProduct().getId(), totalQty);
                }
            }
            return;
        }

        if (item.getKit() != null) {
            // Restore each selected component's stock
            for (OrderKitSelection oks : item.getKitSelections()) {
                int totalQty = item.getQuantity() * oks.getQuantity();
                if (oks.getVariant() != null) {
                    variantRepository.restoreStock(oks.getVariant().getId(), totalQty);
                } else if (oks.getProduct() != null) {
                    productRepository.restoreStock(oks.getProduct().getId(), totalQty);
                }
            }
            return;
        }

        if (item.getVariant() != null) {
            variantRepository.restoreStock(item.getVariant().getId(), item.getQuantity());
        } else {
            productRepository.restoreStock(item.getProduct().getId(), item.getQuantity());
        }
        if (!item.getAllocations().isEmpty()) {
            // Put each unit back where it was drawn from; fulfillmentLocation is only the first of
            // them, or the pickup store.
            for (OrderItemAllocation a : item.getAllocations()) {
                if (locationStockRepository.restoreStock(a.getLocationStockId(), a.getQuantity()) == 0) {
                    log.warn("Location stock row {} missing during restore — leaked {} units (item {})",
                            a.getLocationStockId(), a.getQuantity(), item.getId());
                }
            }
            return;
        }
        // Orders placed before allocations were recorded.
        if (item.getFulfillmentLocation() != null) {
            UUID variantRef = item.getVariant() != null ? item.getVariant().getId() : null;
            locationStockRepository.findByLocationIdAndProductIdAndVariantRef(
                            item.getFulfillmentLocation().getId(), item.getProduct().getId(), variantRef)
                    .ifPresentOrElse(
                            ls -> locationStockRepository.restoreStock(ls.getId(), item.getQuantity()),
                            () -> log.warn("Location stock row missing during restore — leaked {} units. "
                                            + "location={} product={} variant={} item={}",
                                    item.getQuantity(), item.getFulfillmentLocation().getId(),
                                    item.getProduct().getId(), variantRef, item.getId()));
        }
    }

    /** Per-line tolerance (in dollars) used to build the scaled aggregate tolerance below. */
    private static final BigDecimal TOTAL_RECONCILIATION_PER_LINE_TOLERANCE = new BigDecimal("0.01");
    /** Floor — never accept less than a 2¢ drift even on tiny orders. */
    private static final BigDecimal TOTAL_RECONCILIATION_MIN_TOLERANCE = new BigDecimal("0.02");

    /**
     * Sanity-checks {@code finalTotal} against the per-line arithmetic. Any drift larger
     * than {@code max(MIN_TOLERANCE, lines * PER_LINE_TOLERANCE)} is logged at WARN with
     * the breakdown so a pricing-engine regression doesn't quietly bill customers an
     * incorrect amount.
     *
     * <p>R2-L8: scaling tolerance with line count keeps the alarm useful on both small
     * and large orders. A flat $0.02 tolerance fires too often on 100-line orders
     * (legitimate cumulative rounding) and would mask real bugs once operators
     * start ignoring it.
     *
     * <p>Intentionally non-fatal — failing live orders for sub-dollar discrepancies
     * would be a worse customer experience than the discrepancy itself; the log lights
     * up monitoring instead.
     */
    /**
     * Builds the tax destination from the order's fulfillment details: the ship-to address for
     * DELIVERY, or the pickup store's address for PICKUP. A missing jurisdiction component is a hard
     * error rather than a silent fallback, because falling through to the country-level default (often
     * 0%) would quietly under-charge tax:
     * <ul>
     *   <li>PICKUP (origin-based) requires the store to have both a state and a country.</li>
     *   <li>US DELIVERY requires a 2-letter ship-to state — the request only mandates country, so without
     *       this guard a US customer in a taxed state (CA/NY/…) could omit it and be charged no tax.</li>
     * </ul>
     */
    private TaxDestination buildTaxDestination(FulfillmentMethod fulfillmentMethod,
                                               CreateOrderRequest request,
                                               InventoryLocation pickupLocation) {
        if (fulfillmentMethod == FulfillmentMethod.PICKUP) {
            if (pickupLocation == null || !StringUtils.hasText(pickupLocation.getStateProvince())) {
                throw new BadRequestException(
                        "The selected pickup location has no state configured, so sales tax cannot be determined");
            }
            if (!StringUtils.hasText(pickupLocation.getCountry())) {
                throw new BadRequestException(
                        "The selected pickup location has no country configured, so sales tax cannot be determined");
            }
            return new TaxDestination(
                    pickupLocation.getCountry(),
                    pickupLocation.getStateProvince(),
                    pickupLocation.getPostalCode());
        }
        if (TaxJurisdiction.iso2(request.getShipCountry()).equals("US")
                && TaxJurisdiction.iso2(request.getShipState()).isEmpty()) {
            throw new BadRequestException(
                    "A 2-letter shipping state is required for US delivery orders so sales tax can be determined");
        }
        return new TaxDestination(
                request.getShipCountry(),
                request.getShipState(),
                request.getShipPostalCode());
    }

    private void reconcileOrderTotal(List<OrderItem> items,
                                     BigDecimal finalTotal,
                                     BigDecimal couponDiscountAmount,
                                     long loyaltyDiscountCents,
                                     long premiumDiscountCents,
                                     BigDecimal shippingAmount,
                                     BigDecimal taxAmount) {
        BigDecimal lineSum = BigDecimal.ZERO;
        for (OrderItem item : items) {
            BigDecimal lineSubtotal = item.getUnitPrice()
                    .multiply(BigDecimal.valueOf(item.getQuantity()))
                    .subtract(item.getDiscountAmount() == null ? BigDecimal.ZERO : item.getDiscountAmount());
            lineSum = lineSum.add(lineSubtotal);
        }
        BigDecimal loyaltyDiscount = BigDecimal.valueOf(loyaltyDiscountCents).movePointLeft(2);
        BigDecimal premiumDiscount = BigDecimal.valueOf(premiumDiscountCents).movePointLeft(2);
        // Mirror every component folded into finalTotal: post-discount item sum, then the post-tax
        // tender (loyalty + premium) subtracted, then shipping and sales tax added back.
        BigDecimal expected = lineSum
                .subtract(couponDiscountAmount == null ? BigDecimal.ZERO : couponDiscountAmount)
                .subtract(loyaltyDiscount)
                .subtract(premiumDiscount)
                .max(BigDecimal.ZERO)
                .add(shippingAmount == null ? BigDecimal.ZERO : shippingAmount)
                .add(taxAmount == null ? BigDecimal.ZERO : taxAmount);
        BigDecimal drift = finalTotal.subtract(expected).abs();
        BigDecimal scaledTolerance = TOTAL_RECONCILIATION_PER_LINE_TOLERANCE
                .multiply(BigDecimal.valueOf(Math.max(1, items.size())))
                .max(TOTAL_RECONCILIATION_MIN_TOLERANCE);
        if (drift.compareTo(scaledTolerance) > 0) {
            log.warn("[TOTALS] Mismatch beyond {} tolerance — engine finalTotal={} expected={} drift={} (lineSum={}, coupon={}, loyalty={}, lines={})",
                    scaledTolerance, finalTotal, expected, drift, lineSum, couponDiscountAmount, loyaltyDiscount, items.size());
        }
    }

    private void publishSseEvent(Order order, String note, String eventType) {
        if (stringRedisTemplate == null) return;
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    doPublishSseEvent(order, note, eventType);
                }
            });
        } else {
            doPublishSseEvent(order, note, eventType);
        }
    }

    private void doPublishSseEvent(Order order, String note, String eventType) {
        try {
            SseStatusUpdateEvent event = new SseStatusUpdateEvent(
                    UUID.randomUUID(),
                    order.getId(),
                    order.getStatus().name(),
                    order.getTrackingNumber(),
                    order.getCarrier(),
                    null,
                    null,
                    note,
                    Instant.now(),
                    eventType);
            stringRedisTemplate.convertAndSend(
                    "order:stream:" + order.getId(),
                    objectMapper.writeValueAsString(event));
        } catch (Exception e) {
            log.warn("[SSE] Failed to publish SSE event for order {}: {}", order.getId(), e.getMessage());
        }
    }

    private void recordHistory(Order order, OrderHistoryEventType eventType, UUID actorId, String note) {
        OrderStatusHistory h = new OrderStatusHistory();
        h.setOrderId(order.getId());
        h.setEventType(eventType);
        h.setStatus(eventType == OrderHistoryEventType.STATUS_CHANGED ? order.getStatus() : null);
        h.setOccurredAt(Instant.now());
        h.setActorId(actorId);
        h.setNote(note);
        orderStatusHistoryRepository.save(h);
    }

    private OrderCompensation recordCompensation(Order order, CompensationType type, String detail, CompensationStatus status) {
        return recordCompensation(order, type, detail, status, null);
    }

    private OrderCompensation recordCompensation(Order order, CompensationType type, String detail, CompensationStatus status, String errorMessage) {
        OrderCompensation comp = new OrderCompensation();
        comp.setOrder(order);
        comp.setType(type);
        comp.setDetail(detail);
        comp.setStatus(status);
        comp.setErrorMessage(errorMessage);
        comp.setAttempts(status == CompensationStatus.PENDING ? 0 : 1);
        if (status == CompensationStatus.COMPLETED) {
            comp.setCompletedAt(Instant.now());
        }
        compensationRepository.save(comp);
        return comp;
    }

    /**
     * Records an ORDER_CANCELLED adjustment for a single order item after stock has been restored.
     * previousStock/newStock are set to 0 — the restore is atomic and reading before it would be a
     * TOCTOU race. The delta (+qty) and orderId are the authoritative audit values.
     */
    private void recordCancelAdjustment(OrderItem item, UUID orderId) {
        try {
            if (item.getBundle() != null) {
                // One adjustment per bundle constituent
                for (BundleItem bi : item.getBundle().getItems()) {
                    int totalQty = item.getQuantity() * bi.getQuantity();
                    InventoryAdjustment adj = new InventoryAdjustment();
                    adj.setProduct(bi.getProduct());
                    adj.setVariant(bi.getVariant());
                    adj.setDelta(totalQty);
                    adj.setPreviousStock(0);
                    adj.setNewStock(0);
                    adj.setReason(AdjustmentReason.ORDER_CANCELLED);
                    adj.setNote("Bundle order #" + orderId + " cancelled — bundle: " + item.getBundleName());
                    adj.setOrderId(orderId);
                    adjustmentRepository.save(adj);
                }
                return;
            }

            if (item.getKit() != null) {
                // Kit lines have no product of their own, so audit each selected component.
                for (OrderKitSelection oks : item.getKitSelections()) {
                    if (oks.getProduct() == null) continue;
                    InventoryAdjustment adj = new InventoryAdjustment();
                    adj.setProduct(oks.getProduct());
                    adj.setVariant(oks.getVariant());
                    adj.setDelta(item.getQuantity() * oks.getQuantity());
                    adj.setPreviousStock(0);
                    adj.setNewStock(0);
                    adj.setReason(AdjustmentReason.ORDER_CANCELLED);
                    adj.setNote("Kit order #" + orderId + " cancelled — kit: " + item.getKitName());
                    adj.setOrderId(orderId);
                    adjustmentRepository.save(adj);
                }
                return;
            }

            InventoryAdjustment adj = new InventoryAdjustment();
            adj.setProduct(item.getProduct());
            adj.setVariant(item.getVariant());
            adj.setDelta(item.getQuantity()); // positive = stock returned
            adj.setPreviousStock(0);
            adj.setNewStock(0);
            adj.setReason(AdjustmentReason.ORDER_CANCELLED);
            adj.setNote("Order #" + orderId + " cancelled/failed");
            adj.setOrderId(orderId);
            adjustmentRepository.save(adj);
        } catch (Exception e) {
            log.warn("Failed to record cancel adjustment for order {}: {}", orderId, e.getMessage());
        }
    }

    private static String buildRestoreDetail(OrderItem item) {
        if (item.getBundle() != null) {
            return "[BUNDLE:" + item.getBundle().getId() + "] " + item.getQuantity() + " unit(s) of bundle " + item.getBundleName();
        }
        // Kit lines have a null product; label them explicitly so a failed-restore row is not
        // misrecorded as "product unknown". NOTE: kit/bundle restores are multi-component and the
        // string-based retryCompensation() path cannot reconstruct them — restoreItemStock() must
        // succeed on the first pass. Component-level compensation rows are a known follow-up.
        if (item.getKit() != null) {
            return "[KIT:" + item.getKit().getId() + "] " + item.getQuantity() + " unit(s) of kit " + item.getKitName();
        }
        if (item.getVariant() != null) {
            return "[VARIANT] " + item.getQuantity() + " units for variant " + item.getVariant().getId();
        }
        return "Restored " + item.getQuantity() + " units for product " +
                (item.getProduct() != null ? item.getProduct().getId() : "unknown");
    }

    private void acquireVariantLocks(List<UUID> sortedVariantIds, String lockToken, List<String> acquiredLocks) {
        for (UUID variantId : sortedVariantIds) {
            String lockKey = VARIANT_LOCK_PREFIX + variantId;
            boolean acquired = false;

            for (int attempt = 0; attempt < LOCK_RETRY_ATTEMPTS; attempt++) {
                if (cacheService.tryLock(lockKey, lockToken, lockTtlSeconds)) {
                    acquiredLocks.add(lockKey);
                    acquired = true;
                    break;
                }
                try {
                    Thread.sleep(LOCK_RETRY_DELAY_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new ConflictException("Order processing interrupted, please try again");
                }
            }

            if (!acquired) {
                releaseLocks(acquiredLocks, lockToken);
                throw new ConflictException("Variant is currently being purchased by another user, please try again shortly");
            }
        }
    }

    private void acquireLocks(List<UUID> sortedProductIds, String lockToken, List<String> acquiredLocks) {
        for (UUID productId : sortedProductIds) {
            String lockKey = LOCK_PREFIX + productId;
            boolean acquired = false;

            for (int attempt = 0; attempt < LOCK_RETRY_ATTEMPTS; attempt++) {
                if (cacheService.tryLock(lockKey, lockToken, lockTtlSeconds)) {
                    acquiredLocks.add(lockKey);
                    acquired = true;
                    break;
                }
                try {
                    Thread.sleep(LOCK_RETRY_DELAY_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new ConflictException("Order processing interrupted, please try again");
                }
            }

            if (!acquired) {
                releaseLocks(acquiredLocks, lockToken);
                throw new ConflictException("Product is currently being purchased by another user, please try again shortly");
            }
        }
    }

    private void releaseLocks(List<String> lockKeys, String lockToken) {
        for (String lockKey : lockKeys) {
            try {
                cacheService.unlock(lockKey, lockToken);
            } catch (Exception e) {
                log.error("Failed to release lock {}: {}", lockKey, e.getMessage());
            }
        }
    }

    private static UUID extractProductIdFromDetail(String detail) {
        try {
            int idx = detail.lastIndexOf("product ");
            if (idx >= 0) return UUID.fromString(detail.substring(idx + 8).trim());
        } catch (Exception ignored) {}
        return null;
    }

    private static String buildVariantTitle(ProductVariant variant) {
        String title = java.util.stream.Stream.of(variant.getOption1(), variant.getOption2(), variant.getOption3())
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.joining(" / "));
        return title.isBlank() ? null : title;
    }

    private static UUID extractVariantIdFromDetail(String detail) {
        try {
            int idx = detail.lastIndexOf("variant ");
            if (idx >= 0) return UUID.fromString(detail.substring(idx + 8).trim());
        } catch (Exception ignored) {}
        return null;
    }

    // Parses "[LOC:some-uuid] Restored 3 units" → UUID
    private static UUID extractLocationStockIdFromDetail(String detail) {
        try {
            int start = detail.indexOf("[LOC:") + 5;
            int end = detail.indexOf("]", start);
            if (start > 4 && end > start) return UUID.fromString(detail.substring(start, end).trim());
        } catch (Exception ignored) {}
        return null;
    }

    private static int extractQuantityFromDetail(String detail) {
        try {
            int startIdx = detail.indexOf("Restore ") >= 0 ? detail.indexOf("Restore ") + 8 : detail.indexOf("Restored ") + 9;
            int endIdx = detail.indexOf(" units");
            if (startIdx > 0 && endIdx > startIdx) return Integer.parseInt(detail.substring(startIdx, endIdx).trim());
        } catch (Exception ignored) {}
        return -1;
    }

    private static String extractIntentIdFromDetail(String detail) {
        if (detail == null) return null;
        // Structured partial-refund format: "REFUND_PARTIAL:{intentId}:CENTS:{amount}"
        if (detail.startsWith("REFUND_PARTIAL:")) {
            String[] parts = detail.split(":");
            // parts[0]=REFUND_PARTIAL, parts[1]=intentId (may contain underscores), parts[2]=CENTS, parts[3]=amount
            if (parts.length >= 4) return parts[1];
        }
        int idx = detail.lastIndexOf(": ");
        if (idx >= 0) return detail.substring(idx + 2).trim();
        idx = detail.lastIndexOf("intent: ");
        if (idx >= 0) return detail.substring(idx + 8).trim();
        return null;
    }

    /**
     * Extracts the refund amount in cents from a structured PAYMENT_REFUND compensation detail.
     * Returns null for legacy full-refund records (which should call refundPayment with null).
     * Format: "REFUND_PARTIAL:{intentId}:CENTS:{amountCents}"
     */
    private static Long extractRefundCentsFromDetail(String detail) {
        if (detail == null || !detail.startsWith("REFUND_PARTIAL:")) return null;
        try {
            int centsIdx = detail.lastIndexOf(":CENTS:");
            if (centsIdx >= 0) {
                return Long.parseLong(detail.substring(centsIdx + 7).trim());
            }
        } catch (NumberFormatException ignored) {}
        return null;
    }

    @Override
    @Transactional
    public void fulfillPendingBackorders(UUID productId, UUID variantId, int availableQty, UUID fulfillmentLocationId) {
        String lockToken = UUID.randomUUID().toString();
        List<String> acquiredLocks = new ArrayList<>();

        try {
            String productLockKey = LOCK_PREFIX + productId;
            for (int attempt = 0; attempt < LOCK_RETRY_ATTEMPTS; attempt++) {
                if (cacheService.tryLock(productLockKey, lockToken, lockTtlSeconds)) {
                    acquiredLocks.add(productLockKey);
                    break;
                }
                try { Thread.sleep(LOCK_RETRY_DELAY_MS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            }
            if (acquiredLocks.isEmpty()) {
                log.warn("fulfillPendingBackorders: could not acquire product lock for product={} — skipping this run", productId);
                return;
            }

            if (variantId != null) {
                String variantLockKey = VARIANT_LOCK_PREFIX + variantId;
                boolean variantAcquired = false;
                for (int attempt = 0; attempt < LOCK_RETRY_ATTEMPTS; attempt++) {
                    if (cacheService.tryLock(variantLockKey, lockToken, lockTtlSeconds)) {
                        acquiredLocks.add(variantLockKey);
                        variantAcquired = true;
                        break;
                    }
                    try { Thread.sleep(LOCK_RETRY_DELAY_MS); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                }
                if (!variantAcquired) {
                    log.warn("fulfillPendingBackorders: could not acquire variant lock for variant={} — skipping this run", variantId);
                    return;
                }
            }

            List<Order> backorders = (variantId != null)
                    ? orderRepository.findPaidOrdersWithBackorderedVariant(variantId, FulfillmentStatus.BACKORDERED)
                    : orderRepository.findPaidOrdersWithBackorderedProduct(productId, FulfillmentStatus.BACKORDERED);

            int remaining = availableQty;

            for (Order order : backorders) {
                if (remaining <= 0) break;

                for (OrderItem item : order.getItems()) {
                    if (item.getFulfillmentStatus() != FulfillmentStatus.BACKORDERED) continue;
                    if (!productId.equals(item.getProduct().getId())) continue;
                    if (variantId != null && (item.getVariant() == null || !variantId.equals(item.getVariant().getId()))) continue;

                    int qty = item.getQuantity();
                    if (qty > remaining) return; // FIFO: stop rather than skip to a younger order

                    int updated = (variantId != null)
                            ? variantRepository.decrementStock(variantId, qty)
                            : productRepository.decrementStock(productId, qty);

                    if (updated == 0) {
                        log.warn("fulfillPendingBackorders: decrementStock returned 0 for product={} variant={} qty={} — stopping",
                                productId, variantId, qty);
                        return;
                    }

                    remaining -= qty;
                    item.setFulfillmentStatus(FulfillmentStatus.PENDING); // ready for warehouse packing

                    if (fulfillmentLocationId != null) {
                        locationRepository.findById(fulfillmentLocationId).ifPresent(loc -> {
                            item.setFulfillmentLocation(loc);
                            item.setFulfillmentLocationName(loc.getName());
                            // Decrement location stock to match the global decrement above.
                            // Best-effort: location stock drifting low is recoverable; stopping
                            // fulfillment here is not, so we log and continue on failure.
                            UUID variantRef = variantId; // null means product-level stock
                            locationStockRepository
                                    .findByLocationIdAndProductIdAndVariantRef(loc.getId(), productId, variantRef)
                                    .ifPresent(ls -> {
                                        int rows = locationStockRepository.decrementStock(ls.getId(), qty);
                                        if (rows == 0) {
                                            log.warn("fulfillPendingBackorders: location stock insufficient for location={} product={} qty={} — location stock not decremented",
                                                    loc.getId(), productId, qty);
                                        }
                                    });
                        });
                    }

                    // Capture stock before decrement from the JPA entity (loaded in this
                    // transaction, reflects the DB value before our decrementStock call).
                    Integer prevStockVal = (variantId != null && item.getVariant() != null)
                            ? item.getVariant().getStock()
                            : (item.getProduct() != null ? item.getProduct().getStock() : null);

                    InventoryAdjustment adj = new InventoryAdjustment();
                    adj.setProduct(item.getProduct());
                    adj.setVariant(item.getVariant());
                    adj.setDelta(-qty);
                    if (prevStockVal != null) {
                        adj.setPreviousStock(prevStockVal);
                        adj.setNewStock(prevStockVal - qty);
                    } else {
                        adj.setPreviousStock(0);
                        adj.setNewStock(0);
                    }
                    adj.setReason(AdjustmentReason.BACKORDER_FULFILLED);
                    adj.setNote("Backorder fulfilled for order #" + order.getId());
                    adj.setOrderId(order.getId());
                    adjustmentRepository.save(adj);
                }

                // Order remains PAID — the merchant will advance it to PACKED once all items are ready.
                orderRepository.save(order);
            }
        } finally {
            releaseLocks(acquiredLocks, lockToken);
        }
    }

    @Override
    public PagedResponse<CompanyOrderResponse> getCompanyOrders(UUID companyId, UUID ownerId, OrderStatus status,
                                                                java.time.LocalDate deliveryDate, int page, int size) {
        companyAccessService.require(companyId, ownerId, CompanyCapability.FULFILL_ORDERS);

        if (size > 50) size = 50;

        // When filtering the fulfillment queue by requested delivery date, surface orders in date
        // order (earliest slot first); otherwise keep the default newest-first ordering.
        Sort sort = deliveryDate != null
                ? Sort.by(Sort.Direction.ASC, "preferredDeliveryDate")
                : Sort.by(Sort.Direction.DESC, "createdAt");
        Pageable pageable = PageRequest.of(page, size, sort);

        if (deliveryDate != null) {
            if (status != null) {
                return new PagedResponse<>(
                        orderRepository.findAllByProductCompanyIdAndStatusAndPreferredDeliveryDate(companyId, status, deliveryDate, pageable)
                                .map(o -> toCompanyOrderResponse(o, companyId)));
            }
            return new PagedResponse<>(
                    orderRepository.findAllByProductCompanyIdAndPreferredDeliveryDate(companyId, deliveryDate, pageable)
                            .map(o -> toCompanyOrderResponse(o, companyId)));
        }

        if (status != null) {
            return new PagedResponse<>(
                    orderRepository.findAllByProductCompanyIdAndStatus(companyId, status, pageable)
                            .map(o -> toCompanyOrderResponse(o, companyId)));
        }
        return new PagedResponse<>(
                orderRepository.findAllByProductCompanyId(companyId, pageable)
                        .map(o -> toCompanyOrderResponse(o, companyId)));
    }

    @Override
    public CompanyOrderResponse getCompanyOrder(UUID companyId, UUID orderId, UUID ownerId) {
        companyAccessService.require(companyId, ownerId, CompanyCapability.FULFILL_ORDERS);

        Order order = orderRepository.findByIdAndProductCompanyId(orderId, companyId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));

        return toCompanyOrderResponse(order, companyId);
    }

    // -------------------------------------------------------------------------
    // Scheduled delivery slot (Feature 06)
    // -------------------------------------------------------------------------

    /** Allowed lead time for a requested delivery slot, measured from "today" (server clock). */
    private static final int DELIVERY_SLOT_MAX_DAYS_AHEAD = 14;

    @Override
    @Transactional
    @RetryOnConcurrency
    public OrderResponse requestSlot(UUID orderId, UUID userId, SetDeliverySlotRequest request) {
        Order order = orderRepository.findByIdAndUserId(orderId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));

        if (order.getFulfillmentMethod() == FulfillmentMethod.PICKUP) {
            throw new BadRequestException("Delivery slots are not available for pickup orders");
        }
        if (order.getStatus() != OrderStatus.RESERVED && order.getStatus() != OrderStatus.PAID) {
            throw new BadRequestException("A delivery slot can only be set while the order is reserved or paid");
        }

        LocalDate date = request.getPreferredDeliveryDate();
        // Resolve "today" in UTC so the allowed range matches the UTC-based bounds the
        // frontend date picker enforces — avoids a picker offering a date the server then
        // rejects (and vice-versa) when the JVM/browser timezones differ.
        LocalDate today = LocalDate.now(java.time.ZoneOffset.UTC);
        if (date.isBefore(today.plusDays(1)) || date.isAfter(today.plusDays(DELIVERY_SLOT_MAX_DAYS_AHEAD))) {
            throw new BadRequestException("Delivery date must be between tomorrow and "
                    + DELIVERY_SLOT_MAX_DAYS_AHEAD + " days from today");
        }

        order.setPreferredDeliveryDate(date);
        order.setPreferredDeliveryWindow(request.getPreferredDeliveryWindow());
        order.setDeliverySlotStatus(DeliverySlotStatus.REQUESTED);
        Order saved = orderRepository.save(order);

        String window = saved.getPreferredDeliveryWindow() != null
                ? " (" + saved.getPreferredDeliveryWindow().name() + ")" : "";
        String note = "Delivery slot requested for " + date + window;
        recordHistory(saved, OrderHistoryEventType.NOTE, userId, note);
        publishSseEvent(saved, note, "delivery_slot");
        return toResponse(saved);
    }

    @Override
    @Transactional
    @RetryOnConcurrency
    public CompanyOrderResponse confirmSlot(UUID companyId, UUID orderId, UUID ownerId) {
        companyAccessService.require(companyId, ownerId, CompanyCapability.FULFILL_ORDERS);

        Order order = orderRepository.findByIdAndProductCompanyId(orderId, companyId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));

        // The slot is an order-level delivery preference; a single vendor must not act on it
        // for an order that also contains another vendor's items. Mirrors the cancel/return guard.
        requireExclusiveCompanyOrder(order, orderId, companyId);

        DeliverySlotStatus current = order.getDeliverySlotStatus();
        if (current == null) {
            throw new BadRequestException("This order has no requested delivery slot");
        }
        // Only a still-REQUESTED slot may be confirmed. Rejecting other states stops a stale
        // or duplicate PATCH from flipping a CONFIRMED/UNAVAILABLE slot and re-notifying the customer.
        if (current != DeliverySlotStatus.REQUESTED) {
            throw new ConflictException("Delivery slot is already " + current.name().toLowerCase()
                    + " and can no longer be confirmed");
        }

        order.setDeliverySlotStatus(DeliverySlotStatus.CONFIRMED);
        Order saved = orderRepository.save(order);

        String note = "Delivery slot confirmed for " + saved.getPreferredDeliveryDate();
        recordHistory(saved, OrderHistoryEventType.NOTE, ownerId, note);
        publishSseEvent(saved, note, "delivery_slot");
        if (notificationEventPublisher != null) {
            notificationEventPublisher.publish(new NotificationEvent.DeliverySlotConfirmed(
                    saved.getUser().getId(), saved.getId(), saved.getUser().getFirstName(),
                    saved.getPreferredDeliveryDate()));
        }
        return toCompanyOrderResponse(saved, companyId);
    }

    @Override
    @Transactional
    @RetryOnConcurrency
    public CompanyOrderResponse markSlotUnavailable(UUID companyId, UUID orderId, UUID ownerId,
                                                    MarkSlotUnavailableRequest request) {
        companyAccessService.require(companyId, ownerId, CompanyCapability.FULFILL_ORDERS);

        Order order = orderRepository.findByIdAndProductCompanyId(orderId, companyId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));

        requireExclusiveCompanyOrder(order, orderId, companyId);

        DeliverySlotStatus current = order.getDeliverySlotStatus();
        if (current == null) {
            throw new BadRequestException("This order has no requested delivery slot");
        }
        // Idempotent: a retried request or a stale modal submitted after the slot was already
        // marked unavailable must return cleanly without sending the customer another email/push.
        if (current == DeliverySlotStatus.UNAVAILABLE) {
            return toCompanyOrderResponse(order, companyId);
        }

        String reason = request != null ? request.getReason() : null;
        order.setDeliverySlotStatus(DeliverySlotStatus.UNAVAILABLE);
        Order saved = orderRepository.save(order);

        String note = "Delivery slot marked unavailable"
                + (reason != null && !reason.isBlank() ? ": " + reason : "");
        recordHistory(saved, OrderHistoryEventType.NOTE, ownerId, note);
        publishSseEvent(saved, note, "delivery_slot");

        String orderReference = "#" + saved.getId().toString().substring(0, 8).toUpperCase();
        emailService.sendDeliverySlotUnavailableEmail(
                saved.getUser().getId(), saved.notificationEmail(), orderReference,
                saved.getPreferredDeliveryDate(), reason);
        if (notificationEventPublisher != null) {
            notificationEventPublisher.publish(new NotificationEvent.DeliverySlotUnavailable(
                    saved.getUser().getId(), saved.getId(), saved.getUser().getFirstName(), reason));
        }
        return toCompanyOrderResponse(saved, companyId);
    }

    private CompanyOrderResponse toCompanyOrderResponse(Order order, UUID companyId) {
        List<OrderItem> companyItems = order.getItems().stream()
                .filter(item -> item.getBundle() != null
                        ? companyId.equals(item.getBundle().getCompany().getId())
                        : item.getProduct() != null && companyId.equals(item.getProduct().getCompany().getId()))
                .toList();

        BigDecimal total = companyItems.stream()
                .map(item -> item.getUnitPrice().multiply(BigDecimal.valueOf(item.getQuantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        List<OrderItemResponse> itemResponses = companyItems.stream()
                .map(this::toItemResponse)
                .toList();

        return new CompanyOrderResponse(
                order.getId(),
                order.getUser().getId(),
                order.getStatus().name(),
                order.getCurrency(),
                total,
                itemResponses,
                order.getFulfillmentMethod() != null ? order.getFulfillmentMethod().name() : FulfillmentMethod.DELIVERY.name(),
                order.getPickupLocation() != null ? order.getPickupLocation().getId() : null,
                order.getPickupLocationName(),
                order.getPickupReadyAt(),
                order.getPreferredDeliveryDate(),
                order.getPreferredDeliveryWindow() != null ? order.getPreferredDeliveryWindow().name() : null,
                order.getDeliverySlotStatus() != null ? order.getDeliverySlotStatus().name() : null,
                order.getShipRecipientName(),
                order.getShipStreet(),
                order.getShipStreet2(),
                order.getShipCity(),
                order.getShipState(),
                order.getShipPostalCode(),
                order.getShipCountry(),
                order.getShipPhoneNumber(),
                order.getTrackingNumber(),
                order.getCarrier(),
                order.getShippedAt(),
                order.getDeliveredAt(),
                order.getReturnedAt(),
                order.getFulfillmentNote(),
                order.getRefundedAmountCents(),
                order.getAssignedDriverId(),
                order.getCreatedAt());
    }

    // -------------------------------------------------------------------------
    // Shipping rate shopping (Feature 13)
    // -------------------------------------------------------------------------

    /** Stored as the rate id of a delivery order with nothing to ship (gift cards only). */
    private static final String SHIPPING_NOT_REQUIRED = "not-required";

    private backend.configurations.environment.EnvironmentSetting environmentSetting;

    @org.springframework.beans.factory.annotation.Autowired
    public void setEnvironmentSetting(backend.configurations.environment.EnvironmentSetting environmentSetting) {
        this.environmentSetting = environmentSetting;
    }

    @Override
    public List<ShippingRate> getShippingRates(UUID userId, UUID orderId) {
        // Build the request inside a read transaction (touches lazy items/product/location),
        // then make the external call with no DB transaction or locks held.
        ShippingRateRequest request = self().buildShippingRateRequest(userId, orderId);
        return shippingRateService.getRates(request);
    }

    @Transactional(readOnly = true)
    public ShippingRateRequest buildShippingRateRequest(UUID userId, UUID orderId) {
        Order order = orderRepository.findByIdAndUserIdWithItems(orderId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        requireRateableOrder(order);
        return toRateRequest(order);
    }

    @Override
    public OrderResponse confirmShippingRate(UUID userId, UUID orderId, String rateId) {
        if (rateId == null || rateId.isBlank()) {
            throw new BadRequestException("A shipping rate id is required");
        }

        // Serialize concurrent confirms (e.g. double-click) on the same order.
        String lockKey = "confirm-rate:" + orderId;
        String lockToken = UUID.randomUUID().toString();
        if (!cacheService.tryLock(lockKey, lockToken, lockTtlSeconds)) {
            throw new ConflictException("This order's shipping rate is currently being updated, please try again shortly");
        }
        try {
            RateConfirmSnapshot snapshot = self().loadRateConfirmSnapshot(userId, orderId);

            // Re-fetch (cache-first) and match the rate server-side — prevents cost spoofing and
            // surfaces EasyPost rate-id expiry as a clean 400.
            List<ShippingRate> rates = shippingRateService.getRates(snapshot.request());
            ShippingRate selected = rates.stream()
                    .filter(r -> rateId.equals(r.rateId()))
                    .findFirst()
                    .orElseThrow(() -> new BadRequestException(
                            "Selected shipping rate is no longer available; please refresh rates"));

            // Guard against folding a foreign-currency shipping amount into the order total — the
            // rate cents would otherwise be charged in the order's currency at the wrong value.
            String orderCurrency = snapshot.request().currency();
            if (orderCurrency != null && selected.currency() != null
                    && !orderCurrency.equalsIgnoreCase(selected.currency())) {
                throw new BadRequestException("Selected shipping rate currency does not match the order currency");
            }

            // Strip the current shipping AND its tax to get a clean base (items + item tax − discounts),
            // then re-add the new shipping with its own tax. Subtracting the prior shipping tax keeps
            // re-confirmation idempotent rather than compounding tax across repeated rate changes.
            long priorShippingTaxCents = shippingTaxCents(
                    snapshot.currentShippingCents(), snapshot.shippingTaxable(), snapshot.taxRate());
            long baseTotalCents = snapshot.oldTotalCents() - snapshot.currentShippingCents() - priorShippingTaxCents;
            long newShippingTaxCents = shippingTaxCents(
                    selected.totalCents(), snapshot.shippingTaxable(), snapshot.taxRate());
            long newTotalCents = baseTotalCents + selected.totalCents() + newShippingTaxCents;
            boolean hasPaymentIntent = snapshot.paymentIntentId() != null && !snapshot.paymentIntentId().isBlank();

            // Update Stripe first so the charge never exceeds the persisted total. If the DB
            // persist then fails, roll the PaymentIntent back to the prior amount (best-effort).
            if (hasPaymentIntent) {
                paymentService.updatePaymentIntentAmount(snapshot.paymentIntentId(), newTotalCents);
            }
            try {
                return self().applyConfirmedRate(orderId, userId, selected, baseTotalCents, newTotalCents,
                        newShippingTaxCents);
            } catch (Exception ex) {
                if (hasPaymentIntent) {
                    try {
                        paymentService.updatePaymentIntentAmount(snapshot.paymentIntentId(), snapshot.oldTotalCents());
                    } catch (Exception rb) {
                        log.error("PI amount rollback failed — manual reconciliation needed. orderId={} "
                                        + "paymentIntentId={} oldTotalCents={} newTotalCents={}",
                                orderId, snapshot.paymentIntentId(), snapshot.oldTotalCents(), newTotalCents, rb);
                    }
                }
                throw ex;
            }
        } finally {
            cacheService.unlock(lockKey, lockToken);
        }
    }

    /** Read-tx snapshot of the data needed to confirm a rate without holding the tx open across Stripe. */
    private record RateConfirmSnapshot(
            String paymentIntentId,
            long oldTotalCents,
            long currentShippingCents,
            boolean shippingTaxable,
            BigDecimal taxRate,
            ShippingRateRequest request) {}

    @Transactional(readOnly = true)
    public RateConfirmSnapshot loadRateConfirmSnapshot(UUID userId, UUID orderId) {
        Order order = orderRepository.findByIdAndUserIdWithItems(orderId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        requireRateableOrder(order);
        return new RateConfirmSnapshot(
                order.getPaymentIntentId(),
                MoneyUtil.toCents(order.getTotalAmount()),
                order.getShippingCostCents(),
                order.isShippingTaxable(),
                order.getTaxRate(),
                toRateRequest(order));
    }

    /** Sales tax on a shipping amount (cents), or 0 when the jurisdiction doesn't tax shipping. */
    private long shippingTaxCents(long shippingCents, boolean shippingTaxable, BigDecimal taxRate) {
        if (!shippingTaxable || taxRate == null || taxRate.signum() <= 0) {
            return 0L;
        }
        return MoneyUtil.toCents(MoneyUtil.fromCents(shippingCents).multiply(taxRate));
    }

    /**
     * Persists the confirmed rate and the recomputed total inside one transaction. Re-asserts the
     * RESERVED state and re-derives the base from the freshly-read row (under {@code @Version}) so a
     * concurrent change can't be stomped; if the base no longer matches the amount sent to Stripe the
     * transaction is failed so the caller can revert the PaymentIntent.
     */
    @Transactional
    public OrderResponse applyConfirmedRate(UUID orderId, UUID userId, ShippingRate rate,
                                            long expectedBaseCents, long newTotalCents,
                                            long newShippingTaxCents) {
        Order order = orderRepository.findByIdAndUserIdWithItems(orderId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        requireRateableOrder(order);

        // Re-derive the clean base from the freshly-read row (under @Version), stripping the prior
        // shipping and its tax, so a concurrent change can't be stomped.
        long priorShippingCents = order.getShippingCostCents();
        long priorShippingTaxCents = shippingTaxCents(
                priorShippingCents, order.isShippingTaxable(), order.getTaxRate());
        long freshBaseCents = MoneyUtil.toCents(order.getTotalAmount())
                - priorShippingCents - priorShippingTaxCents;
        if (freshBaseCents != expectedBaseCents) {
            throw new ConflictException("Order total changed during rate confirmation, please retry");
        }

        setShippingRate(order, rate);
        order.setTotalAmount(MoneyUtil.fromCents(newTotalCents));

        // Keep the persisted tax in step with the shipping change: swap the prior shipping tax for the
        // new one in both taxAmount and (when shipping is taxable) the taxable base snapshot. This is an
        // order-level adjustment only — shipping is not an OrderItem, so per-line item taxAmount is left
        // untouched (see OrderItem.taxAmount: order.taxAmount == sum(items.taxAmount) + shippingTax).
        order.setTaxAmount(order.getTaxAmount()
                .subtract(MoneyUtil.fromCents(priorShippingTaxCents))
                .add(MoneyUtil.fromCents(newShippingTaxCents))
                .max(BigDecimal.ZERO));
        if (order.isShippingTaxable()) {
            order.setTaxableAmount(order.getTaxableAmount()
                    .subtract(MoneyUtil.fromCents(priorShippingCents))
                    .add(MoneyUtil.fromCents(rate.totalCents()))
                    .max(BigDecimal.ZERO));
        }

        return toResponse(orderRepository.save(order));
    }

    private static void setShippingRate(Order order, ShippingRate rate) {
        order.setShippingRateId(rate.rateId());
        order.setShippingCarrier(rate.carrier());
        order.setShippingServiceCode(rate.serviceCode());
        order.setShippingServiceName(rate.serviceName());
        order.setShippingRateCurrency(rate.currency());
        order.setShippingEstimatedDays(rate.estimatedDays());
        order.setShippingCostCents(rate.totalCents());
        order.setShippingRateQuotedAt(Instant.now());
    }

    /** Rates only apply to a customer's RESERVED, DELIVERY order. */
    private void requireRateableOrder(Order order) {
        if (order.getStatus() != OrderStatus.RESERVED) {
            throw new BadRequestException("Shipping rates can only be selected on a reserved order");
        }
        if (order.getFulfillmentMethod() != null && order.getFulfillmentMethod() != FulfillmentMethod.DELIVERY) {
            throw new BadRequestException("Shipping rates only apply to delivery orders");
        }
        if (order.getItems() == null || order.getItems().isEmpty()
                || SHIPPING_NOT_REQUIRED.equals(order.getShippingRateId())) {
            throw new BadRequestException("Order has no items to ship");
        }
    }

    private ShippingRateRequest toRateRequest(Order order) {
        OrderItem first = order.getItems().get(0);
        InventoryLocation origin = resolveOrigin(first);
        return ParcelRequests.of(
                origin,
                new ParcelRequests.Address(order.getShipStreet(), order.getShipStreet2(), order.getShipCity(),
                        order.getShipState(), order.getShipPostalCode(), order.getShipCountry()),
                order.getItems().stream()
                        .map(item -> new ParcelRequests.Line(item.getProduct(), item.getQuantity()))
                        .toList(),
                environmentSetting.getEasyPost().getDefaultWeightGrams(),
                order.getCurrency());
    }

    /**
     * Origin = the primary active location of the company that fulfils the first item. Falls back to
     * the item's own fulfillment location. v1 rates the whole order from one origin (no split shipment).
     */
    private InventoryLocation resolveOrigin(OrderItem item) {
        InventoryLocation itemLocation = item.getFulfillmentLocation();
        if (itemLocation != null && itemLocation.getCompany() != null) {
            return locationRepository
                    .findFirstByCompanyIdAndActiveTrueOrderByDisplayOrderAscNameAsc(itemLocation.getCompany().getId())
                    .orElse(itemLocation);
        }
        return itemLocation;
    }

    private OrderResponse toResponse(Order order) {
        List<OrderItemResponse> items = order.getItems().stream()
                .map(this::toItemResponse)
                .toList();

        return new OrderResponse(
                order.getId(),
                order.getUser().getId(),
                items,
                order.getTotalAmount(),
                order.getCurrency(),
                order.getStatus().name(),
                order.getPaymentIntentId(),
                order.getPaymentClientSecret(),
                order.getCouponCode(),
                order.getCouponDiscountAmount(),
                order.getTaxAmount(),
                order.getTaxableAmount(),
                order.getTaxRate(),
                order.getTaxSource() != null ? order.getTaxSource().name() : null,
                order.getFulfillmentMethod() != null ? order.getFulfillmentMethod().name() : FulfillmentMethod.DELIVERY.name(),
                order.getPickupLocationName(),
                order.getPickupReadyAt(),
                order.getPreferredDeliveryDate(),
                order.getPreferredDeliveryWindow() != null ? order.getPreferredDeliveryWindow().name() : null,
                order.getDeliverySlotStatus() != null ? order.getDeliverySlotStatus().name() : null,
                order.getShipRecipientName(),
                order.getShipStreet(),
                order.getShipStreet2(),
                order.getShipCity(),
                order.getShipState(),
                order.getShipPostalCode(),
                order.getShipCountry(),
                order.getShipPhoneNumber(),
                order.getTrackingNumber(),
                order.getCarrier(),
                order.getShippedAt(),
                order.getDeliveredAt(),
                order.getReturnedAt(),
                order.getFulfillmentNote(),
                order.getRefundedAmountCents(),
                order.getAssignedDriverId(),
                order.getShippingRateId(),
                order.getShippingCarrier(),
                order.getShippingServiceCode(),
                order.getShippingServiceName(),
                order.getShippingRateCurrency(),
                order.getShippingEstimatedDays(),
                order.getShippingCostCents(),
                order.getShippingRateQuotedAt(),
                order.getCreatedAt(),
                order.getUpdatedAt()
        );
    }

    private OrderItemResponse toItemResponse(OrderItem item) {
        List<backend.dtos.responses.order.KitSelectionResponse> kitSelections = null;
        if (item.getKit() != null && item.getKitSelections() != null) {
            kitSelections = item.getKitSelections().stream()
                    .map(oks -> new backend.dtos.responses.order.KitSelectionResponse(
                            oks.getSlot() != null ? oks.getSlot().getId() : null,
                            oks.getSlotName(),
                            oks.getProduct() != null ? oks.getProduct().getId() : null,
                            oks.getProductName(),
                            oks.getVariant() != null ? oks.getVariant().getId() : null,
                            oks.getVariantTitle(),
                            oks.getVariantSku(),
                            oks.getQuantity(),
                            oks.getUnitPrice()))
                    .toList();
        }
        return new OrderItemResponse(
                item.getId(),
                item.getProduct() != null ? item.getProduct().getId() : null,
                item.getProductName(),
                item.getVariant() != null ? item.getVariant().getId() : null,
                item.getVariantTitle(),
                item.getVariantSku(),
                item.getQuantity(),
                item.getUnitPrice(),
                item.getFulfillmentLocation() != null ? item.getFulfillmentLocation().getId() : null,
                item.getFulfillmentLocationName(),
                item.getFulfillmentStatus(),
                item.getBundle() != null ? item.getBundle().getId() : null,
                item.getBundleName(),
                item.getKit() != null ? item.getKit().getId() : null,
                item.getKitName(),
                kitSelections,
                item.getDiscountAmount(),
                item.getTaxAmount(),
                item.getFulfillmentMethod()
        );
    }

    /** Prices are never converted, so charging them in another currency would change what they are worth. */
    private static void requireCurrency(String itemCurrency, String orderCurrency, String itemName) {
        if (!orderCurrency.equalsIgnoreCase(itemCurrency)) {
            throw new BadRequestException("'" + itemName + "' is sold in " + itemCurrency
                    + " and cannot be ordered in " + orderCurrency.toUpperCase());
        }
    }

    // -------------------------------------------------------------------------
    // Fulfillment transitions (merchant-facing)
    // -------------------------------------------------------------------------

    private void validateTransition(Order order, OrderStatus target, OrderStatus... allowed) {
        if (!Set.of(allowed).contains(order.getStatus())) {
            throw new ConflictException("Cannot transition order " + order.getId()
                    + " to " + target + ": current status is " + order.getStatus());
        }
    }

    @Override
    @Transactional
    @RetryOnConcurrency
    public CompanyOrderResponse markAsPacked(UUID companyId, UUID orderId, UUID ownerId) {
        companyAccessService.require(companyId, ownerId, CompanyCapability.FULFILL_ORDERS);

        Order order = orderRepository.findByIdAndProductCompanyId(orderId, companyId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        // Order-level fulfilment acts on every item; a mixed-vendor order must not be
        // advanced (or its tracking overwritten) by one of its vendors.
        requireExclusiveCompanyOrder(order, orderId, companyId);

        validateTransition(order, OrderStatus.PACKED, OrderStatus.PAID);

        for (OrderItem item : order.getItems()) {
            if (item.getFulfillmentStatus() == FulfillmentStatus.PENDING) {
                item.setFulfillmentStatus(FulfillmentStatus.PACKED);
            }
        }
        order.setStatus(OrderStatus.PACKED);
        order.setPackedAt(Instant.now());
        Order saved = orderRepository.save(order);
        recordHistory(saved, OrderHistoryEventType.STATUS_CHANGED, ownerId, null);
        publishSseEvent(saved, null, "status_update");
        return toCompanyOrderResponse(saved, companyId);
    }

    @Override
    @Transactional
    @RetryOnConcurrency
    public CompanyOrderResponse markAsPickupReady(UUID companyId, UUID orderId, UUID ownerId) {
        companyAccessService.require(companyId, ownerId, CompanyCapability.FULFILL_ORDERS);

        Order order = orderRepository.findByIdAndProductCompanyId(orderId, companyId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        // Order-level fulfilment acts on every item; a mixed-vendor order must not be
        // advanced (or its tracking overwritten) by one of its vendors.
        requireExclusiveCompanyOrder(order, orderId, companyId);

        if (order.getFulfillmentMethod() != FulfillmentMethod.PICKUP) {
            throw new BadRequestException("This order is not a pickup order");
        }

        validateTransition(order, OrderStatus.PACKED, OrderStatus.PAID, OrderStatus.PACKED);

        for (OrderItem item : order.getItems()) {
            if (item.getFulfillmentStatus() == FulfillmentStatus.PENDING
                    || item.getFulfillmentStatus() == FulfillmentStatus.PACKED) {
                item.setFulfillmentStatus(FulfillmentStatus.PICKUP_READY);
            }
        }
        // Order-level status intentionally stays PACKED — PICKUP_READY is item-level only.
        order.setPickupReadyAt(Instant.now());
        Order saved = orderRepository.save(order);
        String locationName = saved.getPickupLocationName() != null ? saved.getPickupLocationName() : "store";
        String pickupNote = "Items ready for pickup at " + locationName;
        recordHistory(saved, OrderHistoryEventType.STATUS_CHANGED, ownerId, pickupNote);
        publishSseEvent(saved, pickupNote, "status_update");
        fulfillmentEventPublisher.publish(new OrderFulfillmentEvent.PickupReady(
                saved.getId(), saved.getUser().getId(), companyId,
                saved.getPickupLocationName(), saved.getPickupReadyAt()));
        return toCompanyOrderResponse(saved, companyId);
    }

    @Override
    @Transactional
    @RetryOnConcurrency
    public CompanyOrderResponse markAsShipped(UUID companyId, UUID orderId, UUID ownerId, ShipOrderRequest request) {
        companyAccessService.require(companyId, ownerId, CompanyCapability.FULFILL_ORDERS);

        Order order = orderRepository.findByIdAndProductCompanyId(orderId, companyId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        // Order-level fulfilment acts on every item; a mixed-vendor order must not be
        // advanced (or its tracking overwritten) by one of its vendors.
        requireExclusiveCompanyOrder(order, orderId, companyId);

        if (order.getFulfillmentMethod() == FulfillmentMethod.PICKUP) {
            throw new BadRequestException("Cannot ship a pickup order — use the pickup-ready endpoint instead");
        }

        validateTransition(order, OrderStatus.SHIPPED, OrderStatus.PACKED, OrderStatus.PARTIALLY_FULFILLED);

        Set<UUID> targetItemIds = (request.itemIds() != null && !request.itemIds().isEmpty())
                ? new java.util.HashSet<>(request.itemIds())
                : null;
        if (targetItemIds != null) {
            Set<UUID> orderItemIds = order.getItems().stream()
                    .map(OrderItem::getId)
                    .collect(java.util.stream.Collectors.toSet());
            if (!orderItemIds.containsAll(targetItemIds)) {
                throw new BadRequestException("itemIds contains items that are not part of this order");
            }
        }

        for (OrderItem item : order.getItems()) {
            if (item.getFulfillmentStatus() != FulfillmentStatus.PACKED) continue;
            if (targetItemIds != null && !targetItemIds.contains(item.getId())) continue;
            item.setFulfillmentStatus(FulfillmentStatus.SHIPPED);
        }

        order.setTrackingNumber(request.trackingNumber());
        if (request.carrier() != null) order.setCarrier(request.carrier());
        if (request.note() != null) order.setFulfillmentNote(request.note());
        order.setShippedAt(Instant.now());

        // Compute order-level status from item statuses
        boolean anyPacked = order.getItems().stream()
                .anyMatch(i -> i.getFulfillmentStatus() == FulfillmentStatus.PACKED
                            || i.getFulfillmentStatus() == FulfillmentStatus.PENDING);
        boolean allDoneOrShipped = order.getItems().stream()
                .allMatch(i -> i.getFulfillmentStatus() == FulfillmentStatus.SHIPPED
                            || i.getFulfillmentStatus() == FulfillmentStatus.CANCELLED
                            || i.getFulfillmentStatus() == FulfillmentStatus.BACKORDERED
                            || i.getFulfillmentStatus() == FulfillmentStatus.PREORDERED);

        if (allDoneOrShipped) {
            order.setStatus(OrderStatus.SHIPPED);
        } else if (anyPacked) {
            order.setStatus(OrderStatus.PARTIALLY_FULFILLED);
        }
        // else: remains PARTIALLY_FULFILLED if called again for remaining items

        Order saved = orderRepository.save(order);
        recordHistory(saved, OrderHistoryEventType.STATUS_CHANGED, ownerId, request.note());
        publishSseEvent(saved, request.note(), "status_update");
        String tn = saved.getTrackingNumber();
        String carrier = saved.getCarrier();
        if (tn != null) {
            fulfillmentEventPublisher.publish(new OrderFulfillmentEvent.Shipped(
                    saved.getId(), saved.getUser().getId(), companyId,
                    tn, carrier, saved.getShippedAt()));
            trackingService.registerTracking(saved.getId(), tn, carrier);
            if (notificationEventPublisher != null) {
                String firstName = saved.getUser().getFirstName();
                notificationEventPublisher.publish(new NotificationEvent.OrderShipped(
                        saved.getUser().getId(), saved.getId(), firstName, tn, carrier));
            }
        }
        return toCompanyOrderResponse(saved, companyId);
    }

    @Override
    @Transactional
    @RetryOnConcurrency
    public CompanyOrderResponse markAsDelivered(UUID companyId, UUID orderId, UUID ownerId) {
        companyAccessService.require(companyId, ownerId, CompanyCapability.FULFILL_ORDERS);

        Order order = orderRepository.findByIdAndProductCompanyId(orderId, companyId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        // Order-level fulfilment acts on every item; a mixed-vendor order must not be
        // advanced (or its tracking overwritten) by one of its vendors.
        requireExclusiveCompanyOrder(order, orderId, companyId);

        if (order.getFulfillmentMethod() == FulfillmentMethod.PICKUP) {
            validateTransition(order, OrderStatus.DELIVERED, OrderStatus.PACKED);
            for (OrderItem item : order.getItems()) {
                if (item.getFulfillmentStatus() == FulfillmentStatus.PICKUP_READY
                        || item.getFulfillmentStatus() == FulfillmentStatus.PACKED
                        || item.getFulfillmentStatus() == FulfillmentStatus.PENDING) {
                    item.setFulfillmentStatus(FulfillmentStatus.DELIVERED);
                }
            }
        } else {
            validateTransition(order, OrderStatus.DELIVERED, OrderStatus.SHIPPED, OrderStatus.PARTIALLY_FULFILLED);
            for (OrderItem item : order.getItems()) {
                if (item.getFulfillmentStatus() == FulfillmentStatus.SHIPPED) {
                    item.setFulfillmentStatus(FulfillmentStatus.DELIVERED);
                }
            }
        }
        order.setDeliveredAt(Instant.now());
        order.setStatus(OrderStatus.DELIVERED);
        Order saved = orderRepository.save(order);
        recordHistory(saved, OrderHistoryEventType.STATUS_CHANGED, ownerId, null);
        publishSseEvent(saved, null, "status_update");
        fulfillmentEventPublisher.publish(new OrderFulfillmentEvent.Delivered(
                saved.getId(), saved.getUser().getId(), companyId, saved.getDeliveredAt()));
        if (notificationEventPublisher != null) {
            notificationEventPublisher.publish(new NotificationEvent.OrderDelivered(
                    saved.getUser().getId(), saved.getId(), saved.getUser().getFirstName()));
        }
        if (workflowEnrollmentService != null) {
            try {
                workflowEnrollmentService.enrol(backend.models.enums.WorkflowTrigger.ORDER_DELIVERED,
                        companyId, saved.getUser().getId());
            } catch (Exception e) {
                log.error("[WORKFLOW] ORDER_DELIVERED enrol failed orderId={}", orderId, e);
            }
        }
        return toCompanyOrderResponse(saved, companyId);
    }

    @Override
    @Transactional
    public void autoMarkDeliveredByTracking(String trackingNumber) {
        Order order = orderRepository.findByTrackingNumber(trackingNumber).orElse(null);
        if (order == null || order.getStatus() == OrderStatus.DELIVERED) return;
        for (OrderItem item : order.getItems()) {
            if (item.getFulfillmentStatus() == FulfillmentStatus.SHIPPED) {
                item.setFulfillmentStatus(FulfillmentStatus.DELIVERED);
            }
        }
        order.setDeliveredAt(Instant.now());
        order.setStatus(OrderStatus.DELIVERED);
        Order saved = orderRepository.save(order);
        recordHistory(saved, OrderHistoryEventType.STATUS_CHANGED, null, "Delivery confirmed by carrier");
        publishSseEvent(saved, "Delivery confirmed by carrier", "status_update");
        UUID companyId = saved.getItems().stream()
                .findFirst()
                .map(i -> i.getProduct().getCompany().getId())
                .orElse(null);
        fulfillmentEventPublisher.publish(new OrderFulfillmentEvent.Delivered(
                saved.getId(), saved.getUser().getId(), companyId, saved.getDeliveredAt()));
        if (workflowEnrollmentService != null && companyId != null) {
            final UUID wfCompanyId = companyId;
            final UUID wfUserId = saved.getUser().getId();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        workflowEnrollmentService.enrol(
                                backend.models.enums.WorkflowTrigger.ORDER_DELIVERED, wfCompanyId, wfUserId);
                    } catch (Exception e) {
                        log.error("[WORKFLOW] ORDER_DELIVERED enrol failed trackingNumber={}", trackingNumber, e);
                    }
                }
            });
        }
    }

    @Override
    @Transactional
    public void publishTrackingCheckpoint(String trackingNumber, String tag, Instant checkpointTime) {
        Order order = orderRepository.findByTrackingNumber(trackingNumber).orElse(null);
        if (order == null) return;
        if (stringRedisTemplate != null) {
            String dedupKey = "tracking:seen:" + trackingNumber + ":" + tag + ":" + checkpointTime;
            Boolean isNew = stringRedisTemplate.opsForValue()
                    .setIfAbsent(dedupKey, "1", java.time.Duration.ofHours(24));
            if (Boolean.FALSE.equals(isNew)) return;
        }
        recordHistory(order, OrderHistoryEventType.TRACKING_CHECKPOINT, null, tag);
        publishSseEvent(order, tag, "tracking_checkpoint");
    }

    @Override
    @Transactional
    public void markPickedUpByDriver(UUID orderId, UUID driverId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        if (!driverId.equals(order.getAssignedDriverId())) {
            throw new backend.exceptions.http.ForbiddenException("Driver is not assigned to this order");
        }
        recordHistory(order, OrderHistoryEventType.DRIVER_PICKED_UP, driverId, "Driver picked up the order");
        publishSseEvent(order, "Driver picked up the order", "driver_checkpoint");
    }

    @Override
    @Transactional
    public void markArrivedByDriver(UUID orderId, UUID driverId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        if (!driverId.equals(order.getAssignedDriverId())) {
            throw new backend.exceptions.http.ForbiddenException("Driver is not assigned to this order");
        }
        recordHistory(order, OrderHistoryEventType.DRIVER_ARRIVED, driverId, "Driver arrived at delivery address");
        publishSseEvent(order, "Driver arrived at delivery address", "driver_checkpoint");
    }

    @Override
    @Transactional
    public void markDeliveredByDriver(UUID orderId, UUID driverId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        if (!driverId.equals(order.getAssignedDriverId())) {
            throw new backend.exceptions.http.ForbiddenException("Driver is not assigned to this order");
        }
        validateTransition(order, OrderStatus.DELIVERED, OrderStatus.SHIPPED, OrderStatus.PARTIALLY_FULFILLED);
        for (OrderItem item : order.getItems()) {
            if (item.getFulfillmentStatus() == FulfillmentStatus.SHIPPED) {
                item.setFulfillmentStatus(FulfillmentStatus.DELIVERED);
            }
        }
        order.setDeliveredAt(Instant.now());
        order.setStatus(OrderStatus.DELIVERED);
        Order saved = orderRepository.save(order);
        recordHistory(saved, OrderHistoryEventType.STATUS_CHANGED, driverId, "Delivered by driver");
        publishSseEvent(saved, "Delivered by driver", "status_update");
        // Immediately clear driver location from cache — after delivery the driver's last
        // known position (potentially their home) must not remain accessible to the customer.
        cacheService.delete("delivery:location:" + orderId);
        cacheService.delete("delivery:ratelimit:" + orderId);
        UUID companyId = saved.getItems().stream()
                .findFirst()
                .map(i -> i.getProduct().getCompany().getId())
                .orElse(null);
        fulfillmentEventPublisher.publish(new OrderFulfillmentEvent.Delivered(
                saved.getId(), saved.getUser().getId(), companyId, saved.getDeliveredAt()));
        if (workflowEnrollmentService != null && companyId != null) {
            final UUID wfCompanyId = companyId;
            final UUID wfUserId = saved.getUser().getId();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        workflowEnrollmentService.enrol(
                                backend.models.enums.WorkflowTrigger.ORDER_DELIVERED, wfCompanyId, wfUserId);
                    } catch (Exception e) {
                        log.error("[WORKFLOW] ORDER_DELIVERED enrol failed orderId={}", orderId, e);
                    }
                }
            });
        }
    }

    @Override
    @Transactional
    public CompanyOrderResponse initiateReturn(UUID companyId, UUID orderId, UUID ownerId, ReturnOrderRequest request) {
        // Check membership before reading the order, so a non-member cannot tell existing
        // order ids (404) from foreign companies (403). ReturnService re-checks.
        companyAccessService.require(companyId, ownerId, CompanyCapability.FULFILL_ORDERS);

        // Load order to translate legacy itemIds → BuyerReturnItemRequest list with full quantities
        Order order = orderRepository.findByIdAndProductCompanyId(orderId, companyId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));

        List<BuyerReturnItemRequest> itemRequests = buildLegacyItemRequests(request.itemIds(), order);

        MerchantInitiateReturnRequest translated = new MerchantInitiateReturnRequest(
                itemRequests,
                null,                           // no reason in legacy request
                request.note(),
                request.restockItems(),
                request.issueRefund() ? null : 0L,  // null=auto-calc, 0=waive
                null                            // auto-select primary return location
        );

        returnService.merchantInitiateReturn(orderId, companyId, ownerId, translated);

        // Re-fetch to pick up all state changes made by ReturnService
        Order updated = orderRepository.findByIdAndProductCompanyId(orderId, companyId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        return toCompanyOrderResponse(updated, companyId);
    }

    /**
     * Translates the legacy ReturnOrderRequest.itemIds (List&lt;Long&gt;) to the new request format.
     * If itemIds is null/empty all returnable items are included. Quantity defaults to the full
     * order-item quantity (the legacy API had no per-item quantity field).
     */
    private List<BuyerReturnItemRequest> buildLegacyItemRequests(List<UUID> itemIds, Order order) {
        List<OrderItem> targets;
        if (itemIds == null || itemIds.isEmpty()) {
            targets = order.getItems().stream()
                    .filter(i -> i.getFulfillmentStatus() == FulfillmentStatus.DELIVERED
                            || i.getFulfillmentStatus() == FulfillmentStatus.SHIPPED)
                    .toList();
        } else {
            Set<UUID> idSet = new java.util.HashSet<>(itemIds);
            targets = order.getItems().stream()
                    .filter(i -> idSet.contains(i.getId()))
                    .toList();
        }
        return targets.stream()
                .map(i -> new BuyerReturnItemRequest(i.getId(), i.getQuantity()))
                .toList();
    }

    // -------------------------------------------------------------------------
    // Risk / fraud engine integration
    // -------------------------------------------------------------------------

    /**
     * Assesses the in-flight order, persists the assessment, and applies the engine's
     * verdict according to the current mode.
     *
     * <ul>
     *   <li>SHADOW mode: always returns (the caller proceeds to Stripe); assessment row
     *       is still written so thresholds can be tuned against real traffic.</li>
     *   <li>ENFORCE + ALLOW: proceeds.</li>
     *   <li>ENFORCE + VERIFY: if the caller supplied a valid {@code riskVerificationToken}
     *       for this user, the token is consumed and the order proceeds. Otherwise the
     *       email step-up has already been dispatched inside the engine and we throw
     *       {@link RiskStepUpRequiredException} so the controller can surface HTTP 428.</li>
     *   <li>ENFORCE + BLOCK: the order is flipped to {@link OrderStatus#UNDER_REVIEW} and a
     *       PENDING {@link RiskReview} row is created. The Stripe call is skipped entirely.</li>
     * </ul>
     */
    private RiskAssessment runRiskAssessment(
            User user,
            Order order,
            Set<UUID> userSegmentIds,
            PricingResult pricing,
            String suppliedVerificationToken) {

        ClientInfo clientInfo = ClientRequestContext.get();
        String fingerprint = (clientInfo != null && clientInfo.userAgent() != null
                && !clientInfo.userAgent().isBlank())
                ? deviceService.computeFingerprint(clientInfo.userAgent())
                : null;

        List<UUID> companyIds = order.getItems().stream()
                .map(item -> item.getProduct() != null ? item.getProduct().getCompany().getId()
                        : (item.getBundle() != null ? item.getBundle().getCompany().getId() : null))
                .filter(Objects::nonNull)
                .distinct()
                .toList();

        UUID riskSubject = riskSubject(order);
        RiskContext ctx = new RiskContext(
                riskSubject,
                order.notificationEmail(),
                user.getCreatedAt(),
                null, // lastLoginAt not currently exposed on User — fine, evaluators treat null as unknown
                userSegmentIds,
                order.getId(),
                order.getTotalAmount(),
                null, // no delivery yet on checkout
                order.getCurrency(),
                order.getCouponCode(),
                pricing != null ? pricing.couponSavings() : null,
                companyIds,
                null, // shippingCountry — GeoIP stub; wire up when Address entity lands
                clientInfo != null ? clientInfo.ip() : null,
                fingerprint,
                clientInfo != null ? clientInfo.userAgent() : null,
                clientInfo != null ? clientInfo.deviceType() : null,
                RiskAssessmentKind.CHECKOUT,
                Instant.now());

        RiskAssessmentResult result = riskEngine.assess(ctx);
        RiskMode mode = riskProperties.getMode();
        RiskAssessment saved = persistAssessment(ctx, result, mode);

        if (mode == RiskMode.SHADOW) {
            log.info("Risk(SHADOW) orderId={} action={} score={}",
                    order.getId(), result.action(), result.totalScore());
            return saved;
        }

        switch (result.action()) {
            case ALLOW -> { /* proceed */ }
            case VERIFY -> {
                if (suppliedVerificationToken == null || suppliedVerificationToken.isBlank()) {
                    throw new RiskStepUpRequiredException(order.getId(), "EMAIL");
                }
                UUID tokenUserId;
                try {
                    tokenUserId = emailVerificationService.consumeVerificationToken(suppliedVerificationToken);
                } catch (RuntimeException ex) {
                    throw new RiskStepUpRequiredException(order.getId(), "EMAIL");
                }
                if (!tokenUserId.equals(riskSubject)) {
                    throw new RiskStepUpRequiredException(order.getId(), "EMAIL");
                }
                // token valid → proceed
            }
            case BLOCK -> {
                order.setStatus(OrderStatus.UNDER_REVIEW);
                RiskReview review = new RiskReview();
                review.setOrderId(order.getId());
                review.setAssessmentId(saved.getId());
                review.setStatus(RiskReviewStatus.PENDING);
                riskReviewRepository.save(review);
            }
        }
        return saved;
    }

    /**
     * Who the risk engine sees: the account, or for a guest an id derived from the contact email.
     * A guest's users row is new with every order, so it would hide their history.
     */
    private static UUID riskSubject(Order order) {
        return order.getContactEmail() != null
                ? GuestUsers.riskSubject(order.getContactEmail()) : order.getUser().getId();
    }

    private RiskAssessment persistAssessment(RiskContext ctx, RiskAssessmentResult result, RiskMode mode) {
        RiskAssessment assessment = new RiskAssessment();
        assessment.setOrderId(ctx.orderId());
        assessment.setUserId(ctx.userId());
        assessment.setDecision(result.action());
        assessment.setScore(result.totalScore());
        assessment.setMode(mode);
        assessment.setKind(ctx.kind());
        assessment.setIp(ctx.clientIp());
        assessment.setDeviceFingerprint(ctx.deviceFingerprint());
        String ua = ctx.userAgent();
        if (ua != null && ua.length() > 512) {
            ua = ua.substring(0, 512);
        }
        assessment.setUserAgent(ua);
        assessment.setReasonsJson(serializeSignals(result));
        return riskAssessmentRepository.save(assessment);
    }

    private String serializeSignals(RiskAssessmentResult result) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            List<Map<String, Object>> signalsJson = new ArrayList<>();
            for (RiskSignal sig : result.signals()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("type", sig.type().name());
                row.put("decision", sig.decision().name());
                row.put("score", sig.scoreContribution());
                row.put("reason", sig.reason());
                signalsJson.add(row);
            }
            payload.put("signals", signalsJson);
            payload.put("warnings", result.warnings());
            return objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            log.warn("Failed to serialize risk signals", e);
            return "{}";
        }
    }

    @Override
    public PagedResponse<RiskReviewResponse> listRiskReviews(UUID companyId, UUID ownerId,
                                                             RiskReviewStatus status, int page, int size) {
        companyAccessService.require(companyId, ownerId, CompanyCapability.FULFILL_ORDERS);
        if (size > 50) size = 50;
        RiskReviewStatus effective = status != null ? status : RiskReviewStatus.PENDING;
        Pageable pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"));
        return new PagedResponse<>(
                riskReviewRepository.findByCompanyIdAndStatus(companyId, effective, pageable)
                        .map(this::toRiskReviewResponse));
    }

    @Override
    @Transactional(readOnly = true)
    public RiskAssessmentResponse getOrderRisk(UUID companyId, UUID orderId, UUID ownerId) {
        companyAccessService.require(companyId, ownerId, CompanyCapability.FULFILL_ORDERS);
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        requireExclusiveCompanyOrder(order, orderId, companyId);
        RiskAssessment latest = riskAssessmentRepository.findTopByOrderIdOrderByCreatedAtDesc(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("No risk assessment on order " + orderId));
        return toRiskAssessmentResponse(latest);
    }

    /**
     * Approving a held order charges the customer, so — like {@link #createOrder} — the Stripe
     * PaymentIntent is created OUTSIDE any transaction: {@link #beginRiskApproval} validates in T1,
     * the intent is created with no DB connection held, and {@link #completeRiskApproval} attaches
     * it in T2. If T2 fails, the orphaned intent is cancelled.
     */
    @Override
    public OrderResponse approveRiskReview(UUID companyId, UUID orderId, UUID ownerId, RiskDecisionRequest req) {
        RiskApproval approval = self().beginRiskApproval(companyId, orderId, ownerId);
        if (approval.amountInCents() == 0) {
            return self().completeRiskApproval(orderId, null, ownerId, req);
        }

        PaymentIntentResult paymentIntent;
        try {
            paymentIntent = paymentService.createPaymentIntent(
                    approval.amountInCents(),
                    approval.currency(),
                    null,
                    Map.of("user_id", String.valueOf(approval.userId()),
                            "order_id", String.valueOf(orderId),
                            "risk_reviewed_by", String.valueOf(ownerId))
            );
        } catch (Exception e) {
            throw new backend.exceptions.http.BadGatewayException(
                    "Failed to create payment intent: " + e.getMessage());
        }

        try {
            return self().completeRiskApproval(orderId, paymentIntent, ownerId, req);
        } catch (Exception e) {
            // Intent was created in Stripe but not attached; cancel it so no orphaned hold remains.
            // Done in its own transaction so a failed cancel leaves a retryable PAYMENT_CANCEL row
            // (mirrors the normal-order failReservedOrder path — logs alone are not durable).
            try {
                self().cancelOrphanedIntent(orderId, paymentIntent.id());
            } catch (Exception ce) {
                log.error("approveRiskReview: failed to record/cancel orphaned intent {} after completion failure: {}",
                        paymentIntent.id(), ce.getMessage());
            }
            throw e;
        }
    }

    /**
     * Cancels a PaymentIntent that was created at Stripe but never attached to its order, recording
     * a {@link CompensationType#PAYMENT_CANCEL} row — COMPLETED on success, or FAILED (retryable by
     * the compensation scheduler) if the cancel call itself fails.
     */
    @Transactional
    public void cancelOrphanedIntent(UUID orderId, String intentId) {
        if (orderRepository.findPaymentViewById(orderId)
                .filter(view -> intentId.equals(view.paymentIntentId())).isPresent()) {
            return; // not orphaned: a retried request attached the same intent
        }
        Order order = orderRepository.findById(orderId).orElse(null);
        try {
            paymentService.cancelPaymentIntent(intentId);
            if (order != null) {
                recordCompensation(order, CompensationType.PAYMENT_CANCEL,
                        "Cancelled payment intent: " + intentId, CompensationStatus.COMPLETED);
            }
        } catch (Exception e) {
            log.error("cancelOrphanedIntent: failed to cancel payment intent {} for order {}: {}",
                    intentId, orderId, e.getMessage());
            if (order != null) {
                recordCompensation(order, CompensationType.PAYMENT_CANCEL,
                        "Cancel payment intent: " + intentId, CompensationStatus.FAILED, e.getMessage());
            }
        }
    }

    /** T1 of {@link #approveRiskReview}: authorize, validate review state, and compute the charge. */
    @Transactional(readOnly = true)
    public RiskApproval beginRiskApproval(UUID companyId, UUID orderId, UUID ownerId) {
        companyAccessService.require(companyId, ownerId, CompanyCapability.FULFILL_ORDERS);
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        requireExclusiveCompanyOrder(order, orderId, companyId);
        if (order.getStatus() != OrderStatus.UNDER_REVIEW) {
            throw new ConflictException("Order is not under review (status=" + order.getStatus() + ")");
        }
        RiskReview review = riskReviewRepository.findByOrderId(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("No pending review for order " + orderId));
        if (review.getStatus() != RiskReviewStatus.PENDING) {
            throw new ConflictException("Review already decided (status=" + review.getStatus() + ")");
        }
        long amountInCents = order.getTotalAmount().multiply(BigDecimal.valueOf(100))
                .setScale(0, RoundingMode.HALF_UP).longValueExact();
        return new RiskApproval(amountInCents, order.getCurrency(), order.getUser().getId());
    }

    /**
     * T2 of {@link #approveRiskReview}: attach the intent, flip to RESERVED, and approve the review.
     * Without an intent there is nothing to charge, so the order goes straight to PAID.
     */
    @Transactional
    public OrderResponse completeRiskApproval(UUID orderId, PaymentIntentResult paymentIntent,
                                              UUID ownerId, RiskDecisionRequest req) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        // Re-check under the T2 transaction in case the review was decided concurrently between phases.
        if (order.getStatus() != OrderStatus.UNDER_REVIEW) {
            throw new ConflictException("Order is not under review (status=" + order.getStatus() + ")");
        }
        RiskReview review = riskReviewRepository.findByOrderId(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("No pending review for order " + orderId));
        if (review.getStatus() != RiskReviewStatus.PENDING) {
            throw new ConflictException("Review already decided (status=" + review.getStatus() + ")");
        }

        if (paymentIntent != null) {
            order.setPaymentIntentId(paymentIntent.id());
            order.setPaymentClientSecret(paymentIntent.clientSecret());
        }
        order.setStatus(OrderStatus.RESERVED);
        // The buyer was not expecting to pay now, so give them longer than a normal checkout hold.
        order.setReservationExpiresAt(Instant.now().plus(Duration.ofHours(reviewApprovedHoldHours)));
        orderRepository.save(order);
        recordHistory(order, OrderHistoryEventType.STATUS_CHANGED, ownerId, "Risk review approved");
        publishSseEvent(order, "Risk review approved", "status_update");

        review.setStatus(RiskReviewStatus.APPROVED);
        review.setDecidedByUserId(ownerId);
        review.setDecidedAt(Instant.now());
        if (req != null && req.getMerchantNote() != null) {
            review.setMerchantNote(req.getMerchantNote());
        }
        riskReviewRepository.save(review);

        if (paymentIntent == null) markPaid(order);
        return toResponse(order);
    }

    /** Carries the validated charge details from {@link #beginRiskApproval} to the Stripe call. */
    public record RiskApproval(long amountInCents, String currency, UUID userId) {}

    @Override
    @Transactional
    public OrderResponse rejectRiskReview(UUID companyId, UUID orderId, UUID ownerId, RiskDecisionRequest req) {
        companyAccessService.require(companyId, ownerId, CompanyCapability.FULFILL_ORDERS);
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        requireExclusiveCompanyOrder(order, orderId, companyId);
        if (order.getStatus() != OrderStatus.UNDER_REVIEW) {
            throw new ConflictException("Order is not under review (status=" + order.getStatus() + ")");
        }
        RiskReview review = riskReviewRepository.findByOrderId(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("No pending review for order " + orderId));
        if (review.getStatus() != RiskReviewStatus.PENDING) {
            throw new ConflictException("Review already decided (status=" + review.getStatus() + ")");
        }

        // Delegate stock-restore + order-cancel to the existing cancel pipeline.
        // A held order has no payment intent yet, so there is nothing to settle with Stripe.
        doCancelOrder(order, backend.models.enums.CancellationReason.RISK_REJECTED, ownerId, false);
        OrderResponse cancelled = toResponse(orderRepository.save(order));

        review.setStatus(RiskReviewStatus.REJECTED);
        review.setDecidedByUserId(ownerId);
        review.setDecidedAt(Instant.now());
        if (req != null && req.getMerchantNote() != null) {
            review.setMerchantNote(req.getMerchantNote());
        }
        riskReviewRepository.save(review);

        return cancelled;
    }

    private RiskReviewResponse toRiskReviewResponse(RiskReview review) {
        RiskReviewResponse r = new RiskReviewResponse();
        r.setId(review.getId());
        r.setOrderId(review.getOrderId());
        r.setAssessmentId(review.getAssessmentId());
        r.setStatus(review.getStatus());
        r.setDecidedByUserId(review.getDecidedByUserId());
        r.setDecidedAt(review.getDecidedAt());
        r.setMerchantNote(review.getMerchantNote());
        r.setCreatedAt(review.getCreatedAt());
        if (review.getAssessmentId() != null) {
            riskAssessmentRepository.findById(review.getAssessmentId()).ifPresent(a -> {
                r.setScore(a.getScore());
                r.setTopReason(topReason(a));
            });
        }
        return r;
    }

    @Override
    @Transactional(readOnly = true)
    public Order findExclusiveCompanyOrder(UUID companyId, UUID orderId) {
        Order order = orderRepository.findByIdAndProductCompanyId(orderId, companyId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
        requireExclusiveCompanyOrder(order, orderId, companyId);
        return order;
    }

    private void requireExclusiveCompanyOrder(Order order, UUID orderId, UUID companyId) {
        if (!orderBelongsExclusivelyToCompany(order, companyId)) {
            throw new ResourceNotFoundException("Order not found with id: " + orderId);
        }
    }

    private boolean orderBelongsExclusivelyToCompany(Order order, UUID companyId) {
        return order.getItems() != null
                && !order.getItems().isEmpty()
                && order.getItems().stream()
                .map(this::findOwningCompanyId)
                .allMatch(itemCompanyId -> companyId.equals(itemCompanyId));
    }

    private UUID findOwningCompanyId(OrderItem item) {
        if (item.getBundle() != null && item.getBundle().getCompany() != null) {
            return item.getBundle().getCompany().getId();
        }
        if (item.getKit() != null && item.getKit().getCompany() != null) {
            return item.getKit().getCompany().getId();
        }
        if (item.getProduct() != null && item.getProduct().getCompany() != null) {
            return item.getProduct().getCompany().getId();
        }
        return null;
    }

    private String topReason(RiskAssessment a) {
        String json = a.getReasonsJson();
        if (json == null || json.isBlank()) return null;
        try {
            var tree = objectMapper.readTree(json);
            var signals = tree.get("signals");
            if (signals == null || !signals.isArray()) return null;
            com.fasterxml.jackson.databind.JsonNode best = null;
            int bestScore = -1;
            for (var s : signals) {
                int sc = s.has("score") ? s.get("score").asInt() : 0;
                if (sc > bestScore) {
                    bestScore = sc;
                    best = s;
                }
            }
            return best != null && best.has("reason") ? best.get("reason").asText() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private void recordFailedPaymentAttempt(Order order, String paymentIntentId, String reason) {
        try {
            // The address the order was placed from: a webhook carries no client address.
            String ip = riskAssessmentRepository.findTopByOrderIdOrderByCreatedAtDesc(order.getId())
                    .map(RiskAssessment::getIp)
                    .orElse(null);
            FailedPaymentAttempt attempt = new FailedPaymentAttempt(
                    riskSubject(order),
                    order.getId(),
                    ip,
                    paymentIntentId,
                    reason);
            failedPaymentAttemptRepository.save(attempt);
        } catch (Exception ex) {
            // Best-effort telemetry — do not let signal capture break the webhook.
            log.warn("Failed to record FailedPaymentAttempt for orderId={}", order.getId(), ex);
        }
    }

    private RiskAssessmentResponse toRiskAssessmentResponse(RiskAssessment a) {
        List<RiskSignalResponse> signalList = new ArrayList<>();
        if (a.getReasonsJson() != null && !a.getReasonsJson().isBlank()) {
            try {
                var tree = objectMapper.readTree(a.getReasonsJson());
                var signals = tree.get("signals");
                if (signals != null && signals.isArray()) {
                    for (var s : signals) {
                        signalList.add(new RiskSignalResponse(
                                backend.models.enums.RiskSignalType.valueOf(s.get("type").asText()),
                                backend.models.enums.RiskDecision.valueOf(s.get("decision").asText()),
                                s.has("score") ? s.get("score").asInt() : 0,
                                s.has("reason") ? s.get("reason").asText() : null));
                    }
                }
            } catch (Exception e) {
                log.warn("Failed to parse risk assessment reasons for id={}", a.getId(), e);
            }
        }
        return new RiskAssessmentResponse(
                a.getId(),
                a.getOrderId(),
                a.getUserId(),
                a.getDecision(),
                a.getScore(),
                a.getMode(),
                a.getKind(),
                a.getIp(),
                a.getDeviceFingerprint(),
                a.getUserAgent(),
                a.getCreatedAt(),
                signalList);
    }

    // -------------------------------------------------------------------------
    // Subscription renewals
    // -------------------------------------------------------------------------

    @Override
    @Transactional
    public Order createRenewalOrder(Subscription subscription, String stripeInvoiceId, long amountPaidCents) {
        // Sales tax (Feature 14) is intentionally not recomputed here: Stripe has already charged
        // amountPaidCents for this invoice, so the order total is fixed upstream and adding
        // destination-based tax on top would mismatch the captured amount. Renewal orders therefore
        // persist taxAmount=0 / taxSource=NONE. Tax-aware subscription invoicing is a follow-up.
        // Idempotency: invoice.paid can be delivered more than once.
        Order existing = orderRepository.findByStripeInvoiceId(stripeInvoiceId).orElse(null);
        if (existing != null) {
            return existing;
        }

        if (subscription.getItems().isEmpty()) {
            throw new BadRequestException("Cannot create renewal order: subscription has no items");
        }

        BigDecimal totalAmount = BigDecimal.valueOf(amountPaidCents)
                .movePointLeft(2)
                .setScale(2, RoundingMode.HALF_UP);

        Order order = new Order();
        order.setUser(subscription.getUser());
        order.setStatus(OrderStatus.PAID);
        order.setTotalAmount(totalAmount);
        order.setCurrency(subscription.getCurrency());
        order.setSubscription(subscription);
        order.setRenewal(true);
        order.setStripeInvoiceId(stripeInvoiceId);
        order.setPaidAt(Instant.now());
        order.setCompensated(true); // No reservation lifecycle: this order is born paid.

        // Collect and sort IDs to acquire locks in consistent order (prevents deadlock).
        java.util.TreeSet<UUID> renewalProductIds = new java.util.TreeSet<>();
        java.util.TreeSet<UUID> renewalVariantIds = new java.util.TreeSet<>();
        for (SubscriptionItem si : subscription.getItems()) {
            renewalProductIds.add(si.getProduct().getId());
            if (si.getVariant() != null) renewalVariantIds.add(si.getVariant().getId());
        }
        String renewalLockToken = UUID.randomUUID().toString();
        List<String> renewalLocks = new ArrayList<>();
        try {
            acquireLocks(new ArrayList<>(renewalProductIds), renewalLockToken, renewalLocks);
            acquireVariantLocks(new ArrayList<>(renewalVariantIds), renewalLockToken, renewalLocks);
        } catch (ConflictException e) {
            // Best-effort: proceed without lock rather than failing the entire renewal.
            // Concurrent renewals for the same subscription are rare; the BACKORDERED
            // path handles the stock=0 case gracefully.
            log.warn("createRenewalOrder: could not acquire all locks for invoice {} — proceeding without full lock coverage", stripeInvoiceId);
        }

        // Stripe already charged this invoice, so we can't reject the renewal outright. Instead we
        // revalidate each product's current availability and, if anything was discontinued since the
        // subscription was created, park the order UNDER_REVIEW for the merchant to fulfil-or-refund
        // rather than silently shipping a no-longer-sold product.
        List<String> unavailableReasons = new ArrayList<>();
        try {
            for (SubscriptionItem si : subscription.getItems()) {
                Product product = si.getProduct();
                int qty = si.getQuantity();

                if (!product.isSubscribable() || product.getStatus() != ProductStatus.ACTIVE
                        || !product.isListed() || !product.isPurchasable()) {
                    unavailableReasons.add("product " + product.getId() + " (" + product.getName() + ")");
                }

                OrderItem item = new OrderItem();
                item.setOrder(order);
                item.setProduct(product);
                item.setProductName(product.getName());
                item.setQuantity(qty);
                item.setUnitPrice(BigDecimal.valueOf(si.getUnitPriceCents()).movePointLeft(2));

                if (si.getVariant() != null) {
                    ProductVariant variant = si.getVariant();
                    item.setVariant(variant);
                    item.setVariantTitle(buildVariantTitle(variant));
                    item.setVariantSku(variant.getSku());
                    if (!variant.isPurchasable()) {
                        unavailableReasons.add("variant " + variant.getId());
                    }

                    int updated = variantRepository.decrementStock(variant.getId(), qty);
                    if (updated == 0) {
                        item.setFulfillmentStatus(FulfillmentStatus.BACKORDERED);
                    }
                } else {
                    int updated = productRepository.decrementStock(product.getId(), qty);
                    if (updated == 0) {
                        item.setFulfillmentStatus(FulfillmentStatus.BACKORDERED);
                    }
                }

                order.getItems().add(item);
            }
        } finally {
            releaseLocks(renewalLocks, renewalLockToken);
        }

        if (!unavailableReasons.isEmpty()) {
            // A line was discontinued since the subscription was created. Restore the stock we just
            // decremented and persist the renewal as CANCELLED. The caller (handleInvoicePaid) then
            // refunds the already-charged invoice and cancels the subscription. We deliberately skip
            // sub-order/commission creation for a cancelled renewal.
            for (OrderItem item : order.getItems()) {
                try {
                    restoreItemStock(item);
                } catch (Exception e) {
                    log.error("[SUBSCRIPTION] Failed to restore stock for cancelled renewal item on invoice {}: {}",
                            stripeInvoiceId, e.getMessage());
                }
            }
            order.setStatus(OrderStatus.CANCELLED);
            order.setCancelledAt(Instant.now());
            order.setCancellationReason(backend.models.enums.CancellationReason.OUT_OF_STOCK);
            order.setFailureReason("Renewal auto-cancelled — items no longer available for sale: "
                    + String.join(", ", unavailableReasons));
            log.error("[SUBSCRIPTION] Renewal for invoice {} (subscription {}) auto-cancelled (unavailable: {}) "
                            + "— caller will refund the invoice and cancel the subscription",
                    stripeInvoiceId, subscription.getId(), unavailableReasons);
            Order savedCancelled;
            try {
                savedCancelled = orderRepository.save(order);
            } catch (DataIntegrityViolationException e) {
                return orderRepository.findByStripeInvoiceId(stripeInvoiceId)
                        .orElseThrow(() -> new IllegalStateException(
                                "Cancelled renewal save failed on duplicate invoice but existing row not found: "
                                        + stripeInvoiceId, e));
            }
            // Record the inventory audit rows only after the order is persisted: the @UuidGenerator
            // assigns the id at persist time, so order.getId() is null before save() and would
            // otherwise produce "Order #null cancelled/failed" audit rows with no traceable link.
            for (OrderItem item : savedCancelled.getItems()) {
                recordCancelAdjustment(item, savedCancelled.getId());
            }
            return savedCancelled;
        }

        boolean hasMarketplaceItems = stampVendorIds(order.getItems());
        Order saved;
        try {
            saved = orderRepository.save(order);
        } catch (DataIntegrityViolationException e) {
            // Concurrent invoice.paid delivery — the unique constraint on stripe_invoice_id
            // rejected the duplicate insert. Treat as idempotent success.
            return orderRepository.findByStripeInvoiceId(stripeInvoiceId)
                    .orElseThrow(() -> new IllegalStateException(
                            "Renewal order save failed on duplicate invoice but existing row not found: " + stripeInvoiceId, e));
        }

        if (hasMarketplaceItems) {
            saved.setMarketplaceOrder(true);
            createSubOrders(saved, saved.getItems());
            saved = orderRepository.save(saved);
            recordSubOrderCommission(saved);
        }

        // Stripe has already been paid for a renewal.
        orderEmailRepository.enqueue(saved.getId(), OrderEmail.RECEIPT, Instant.now());

        return saved;
    }

    // -------------------------------------------------------------------------
    // B2B quote conversion (Feature 12)
    // -------------------------------------------------------------------------

    @Override
    public OrderResponse createOrderFromQuote(backend.services.intf.orders.QuoteOrderSpec spec) {
        // Sales tax (Feature 14) is not applied here: the B2B quote total is the agreed, invoiced
        // amount, and B2B sales are frequently tax-exempt (resale certificates). These orders persist
        // taxAmount=0 / taxSource=NONE; jurisdiction-aware B2B tax is a follow-up.
        if (spec.immediate()) {
            // Same two-phase pattern as createOrder: the Stripe call runs outside any transaction.
            OrderReservation reservation;
            try {
                reservation = self().reserveQuoteOrder(spec);
            } catch (DataIntegrityViolationException e) {
                // Lost the unique b2b_quote_id race (per-buyer lock had expired): the winning accept's
                // order is already committed. Recover here — outside the now rolled-back T1 — by
                // returning the existing order in a fresh transaction rather than surfacing a 500.
                return self().loadQuoteOrderResponse(spec.quoteId());
            }
            // Idempotent: an order already existed for this quote (retry / lock expiry) — return it.
            if (reservation.response() != null) {
                return reservation.response();
            }
            Order reserved = reservation.order();
            PaymentIntentResult paymentIntent;
            try {
                paymentIntent = paymentService.createPaymentIntent(
                        reservation.amountInCents(), reservation.currency(), null,
                        Map.of("user_id", String.valueOf(spec.buyerUserId()),
                               "order_id", String.valueOf(reserved.getId()),
                               "quote_id", String.valueOf(spec.quoteId())));
            } catch (Exception e) {
                failReservedOrderQuietly(reserved, "Payment intent creation failed: " + e.getMessage(), null);
                throw e;
            }
            OrderResponse response;
            try {
                response = self().attachPaymentIntent(reserved, paymentIntent);
            } catch (Exception e) {
                failReservedOrderQuietly(reserved,
                        "Failed to attach payment intent: " + e.getMessage(), paymentIntent.id());
                throw e;
            }
            return response;
        }
        // Net terms: single transaction, order born PAID, no Stripe. Payment is tracked separately
        // via the B2BInvoice issued by B2BInvoiceService.
        try {
            return self().createNetTermsQuoteOrder(spec);
        } catch (DataIntegrityViolationException e) {
            // Lost the unique b2b_quote_id race — return the committed winner from a fresh tx.
            return self().loadQuoteOrderResponse(spec.quoteId());
        }
    }

    /** Fresh-tx lookup of the order a quote converted to; used to recover from a unique-constraint race. */
    @Transactional(readOnly = true)
    public OrderResponse loadQuoteOrderResponse(UUID quoteId) {
        Order order = orderRepository.findByB2bQuoteId(quoteId)
                .orElseThrow(() -> new IllegalStateException(
                        "Quote order constraint race but no committed order found for quote: " + quoteId));
        return toResponse(order);
    }

    /** T1 for an IMMEDIATE quote order: builds and persists the RESERVED order (no Stripe call here). */
    @Transactional
    public OrderReservation reserveQuoteOrder(backend.services.intf.orders.QuoteOrderSpec spec) {
        // Idempotent on the quote: if this quote already converted, return its order (terminal).
        Order existing = orderRepository.findByB2bQuoteId(spec.quoteId()).orElse(null);
        if (existing != null) {
            return OrderReservation.terminal(toResponse(existing));
        }
        User buyer = userRepository.findById(spec.buyerUserId())
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + spec.buyerUserId()));
        String currency = spec.currency() != null ? spec.currency().toLowerCase() : "usd";
        Order order = new Order();
        order.setUser(buyer);
        order.setStatus(OrderStatus.RESERVED);
        order.setReservationExpiresAt(Instant.now().plus(Duration.ofMinutes(holdMinutes)));
        order.setCurrency(currency);
        order.setCompensated(false);
        order.setB2bQuoteId(spec.quoteId());
        order.setTotalAmount(BigDecimal.valueOf(spec.totalCents()).movePointLeft(2).setScale(2, RoundingMode.HALF_UP));
        populateQuoteOrderItems(order, spec.lines());
        // A unique b2b_quote_id violation must surface here (saveAndFlush, translated to
        // DataIntegrityViolationException) so it propagates out of this transaction and is recovered
        // by the non-transactional caller — an in-method catch could not, as the tx is already doomed.
        Order saved = persistWithMarketplace(order);
        return OrderReservation.pending(saved, spec.totalCents(), currency, buyer.getEmail(), buyer.getFirstName());
    }

    /** Net-terms quote order: born PAID so it fulfills normally; payment tracked via B2BInvoice. */
    @Transactional
    public OrderResponse createNetTermsQuoteOrder(backend.services.intf.orders.QuoteOrderSpec spec) {
        // Idempotent on the quote: if this quote already converted, return its order.
        Order existing = orderRepository.findByB2bQuoteId(spec.quoteId()).orElse(null);
        if (existing != null) {
            return toResponse(existing);
        }
        User buyer = userRepository.findById(spec.buyerUserId())
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + spec.buyerUserId()));
        String currency = spec.currency() != null ? spec.currency().toLowerCase() : "usd";
        Order order = new Order();
        order.setUser(buyer);
        order.setStatus(OrderStatus.PAID);
        order.setCurrency(currency);
        order.setCompensated(true); // no reservation lifecycle: net-terms orders are born ready to fulfil
        order.setB2bQuoteId(spec.quoteId());
        order.setTotalAmount(BigDecimal.valueOf(spec.totalCents()).movePointLeft(2).setScale(2, RoundingMode.HALF_UP));
        populateQuoteOrderItems(order, spec.lines());
        // saveAndFlush (in persistWithMarketplace) raises a unique b2b_quote_id violation synchronously
        // so the non-transactional caller can recover; an in-method catch could not (tx already doomed).
        Order saved = persistWithMarketplace(order);
        publishOrderWebhookEvent(saved, WebhookEventType.ORDER_CREATED);
        return toResponse(saved);
    }

    /** Saves the order, then stamps marketplace vendor ids / sub-orders / commission if applicable. */
    private Order persistWithMarketplace(Order order) {
        boolean marketplace = stampVendorIds(order.getItems());
        // saveAndFlush so a unique-constraint violation (e.g. duplicate b2b_quote_id) is raised and
        // translated to DataIntegrityViolationException now, not deferred to transaction commit.
        Order saved = orderRepository.saveAndFlush(order);
        if (marketplace) {
            saved.setMarketplaceOrder(true);
            createSubOrders(saved, saved.getItems());
            saved = orderRepository.save(saved);
            recordSubOrderCommission(saved);
        }
        return saved;
    }

    /**
     * Builds order items from quote lines at the pre-negotiated unit prices (no promotion engine),
     * decrementing stock under product/variant locks and falling back to BACKORDERED on shortfall —
     * mirroring the stock mechanics of {@link #createRenewalOrder}.
     */
    private void populateQuoteOrderItems(Order order, List<backend.services.intf.orders.QuoteOrderSpec.QuoteOrderLine> lines) {
        java.util.TreeSet<UUID> productIds = new java.util.TreeSet<>();
        java.util.TreeSet<UUID> variantIds = new java.util.TreeSet<>();
        for (var line : lines) {
            productIds.add(line.productId());
            if (line.variantId() != null) variantIds.add(line.variantId());
        }
        String lockToken = UUID.randomUUID().toString();
        List<String> locks = new ArrayList<>();
        try {
            acquireLocks(new ArrayList<>(productIds), lockToken, locks);
            acquireVariantLocks(new ArrayList<>(variantIds), lockToken, locks);
        } catch (RuntimeException e) {
            // Unlike createRenewalOrder (where Stripe already charged, so we cannot abort), a
            // buyer-initiated quote conversion has committed nothing yet — abort under contention
            // instead of decrementing stock without full lock coverage, matching createOrder's
            // stronger guarantee. The enclosing order-creation transaction rolls back cleanly.
            releaseLocks(locks, lockToken);
            throw e;
        }
        try {
            for (var line : lines) {
                Product product = productRepository.findById(line.productId())
                        .orElseThrow(() -> new ResourceNotFoundException("Product not found with id: " + line.productId()));
                OrderItem item = new OrderItem();
                item.setOrder(order);
                item.setProduct(product);
                item.setProductName(product.getName());
                item.setQuantity(line.quantity());
                item.setUnitPrice(BigDecimal.valueOf(line.unitPriceCents()).movePointLeft(2));
                if (line.variantId() != null) {
                    ProductVariant variant = variantRepository.findById(line.variantId())
                            .orElseThrow(() -> new ResourceNotFoundException("Variant not found with id: " + line.variantId()));
                    item.setVariant(variant);
                    item.setVariantTitle(buildVariantTitle(variant));
                    item.setVariantSku(variant.getSku());
                    int updated = variantRepository.decrementStock(variant.getId(), line.quantity());
                    if (updated == 0) item.setFulfillmentStatus(FulfillmentStatus.BACKORDERED);
                } else {
                    int updated = productRepository.decrementStock(product.getId(), line.quantity());
                    if (updated == 0) item.setFulfillmentStatus(FulfillmentStatus.BACKORDERED);
                }
                order.getItems().add(item);
            }
        } finally {
            releaseLocks(locks, lockToken);
        }
    }

    // -------------------------------------------------------------------------
    // Marketplace helpers
    // -------------------------------------------------------------------------

    /**
     * For each item whose product is listed on a marketplace, resolves the owning
     * MarketplaceVendor and stamps {@code item.vendorId}. Uses a single batch query
     * per marketplace to avoid N+1 lookups.
     *
     * <p>Returns true if at least one item was successfully attributed to a vendor — this drives
     * the {@code marketplaceOrder} flag and sub-order creation. A product carrying a
     * {@code marketplaceId} but with no matching MarketplaceVendor row is logged at ERROR (data
     * corruption) and left unattributed rather than aborting the whole order; such a line simply
     * won't produce a sub-order.
     */
    private boolean stampVendorIds(List<OrderItem> items) {
        // Group product company IDs by marketplace
        Map<UUID, Set<UUID>> marketplaceToCompanyIds = new HashMap<>();
        for (OrderItem item : items) {
            if (item.getProduct() != null && item.getProduct().getMarketplaceId() != null) {
                marketplaceToCompanyIds
                        .computeIfAbsent(item.getProduct().getMarketplaceId(), k -> new HashSet<>())
                        .add(item.getProduct().getCompany().getId());
            }
        }
        if (marketplaceToCompanyIds.isEmpty()) return false;

        // Batch-lookup vendors per marketplace, building a (marketplaceId:companyId) -> vendorId map.
        Map<String, UUID> vendorIdByKey = new HashMap<>();
        for (Map.Entry<UUID, Set<UUID>> entry : marketplaceToCompanyIds.entrySet()) {
            UUID mId = entry.getKey();
            for (MarketplaceVendor mv : marketplaceVendorRepository
                    .findByMarketplaceIdAndVendorCompanyIdIn(mId, entry.getValue())) {
                vendorIdByKey.put(mId + ":" + mv.getVendorCompany().getId(), mv.getId());
            }
        }

        // Stamp each marketplace line with its owning MarketplaceVendor id so historic
        // attribution survives later product ownership changes.
        boolean anyStamped = false;
        for (OrderItem item : items) {
            if (item.getProduct() == null || item.getProduct().getMarketplaceId() == null) continue;
            UUID vendorId = vendorIdByKey.get(
                    item.getProduct().getMarketplaceId() + ":" + item.getProduct().getCompany().getId());
            if (vendorId != null) {
                item.setVendorId(vendorId);
                anyStamped = true;
            } else {
                log.error("[MARKETPLACE] No MarketplaceVendor for product {} (marketplace {} company {}) — "
                                + "line left unattributed; commission/payout will not be recorded for it",
                        item.getProduct().getId(), item.getProduct().getMarketplaceId(),
                        item.getProduct().getCompany().getId());
            }
        }
        return anyStamped;
    }

    /**
     * Groups items by vendorId and creates one {@link SubOrder} per vendor.
     * Updates each item's {@code subOrderId}. Items with no vendorId (standalone products in a
     * mixed cart) are skipped.
     *
     * <p>Order-level discounts (coupon, loyalty, premium) are not encoded per line, so each
     * sub-order's commissionable {@code totalAmount} is the vendor's net line value scaled by
     * {@code collected / allLinesNet} (capped at 1). This pro-rates those discounts across all
     * lines by value, guaranteeing the sum of sub-order totals never exceeds what the platform
     * actually collected — so vendor commission/payout is never computed on more than was charged.
     */
    private void createSubOrders(Order order, List<OrderItem> items) {
        Map<UUID, List<OrderItem>> byVendor = items.stream()
                .filter(i -> i.getVendorId() != null)
                .collect(Collectors.groupingBy(OrderItem::getVendorId));
        if (byVendor.isEmpty()) return;

        Map<UUID, MarketplaceVendor> vendorById = marketplaceVendorRepository.findAllById(byVendor.keySet())
                .stream().collect(Collectors.toMap(MarketplaceVendor::getId, v -> v));

        // Distribute what was collected for the goods across every line by value. allLinesNet is the
        // post-promotion subtotal; the charged total is lower after loyalty and Premium. Shipping and
        // tax are not the vendors' money, so they must not make up for those discounts.
        BigDecimal allLinesNet = items.stream().map(this::lineNet).reduce(BigDecimal.ZERO, BigDecimal::add);
        // Store credit is the platform's money, so it counts as collected.
        BigDecimal collected = order.getTotalAmount() != null
                ? order.getTotalAmount()
                        .add(MoneyUtil.fromCents(order.getCreditAppliedCents()))
                        .subtract(MoneyUtil.fromCents(order.getShippingCostCents()))
                        .subtract(order.getTaxAmount() != null ? order.getTaxAmount() : BigDecimal.ZERO)
                        .max(BigDecimal.ZERO)
                : allLinesNet;
        BigDecimal scale = (allLinesNet.signum() > 0 && collected.compareTo(allLinesNet) < 0)
                ? collected.divide(allLinesNet, 10, RoundingMode.HALF_UP)
                : BigDecimal.ONE;

        // Resolve vendors and their raw (pre-discount) subtotals, skipping unresolved vendors.
        record VendorGroup(MarketplaceVendor vendor, List<OrderItem> items, BigDecimal subtotal) {}
        List<VendorGroup> groups = new ArrayList<>();
        for (Map.Entry<UUID, List<OrderItem>> entry : byVendor.entrySet()) {
            MarketplaceVendor vendor = vendorById.get(entry.getKey());
            if (vendor == null) {
                log.warn("[MARKETPLACE] createSubOrders: vendor {} not found — {} item(s) left unattributed",
                        entry.getKey(), entry.getValue().size());
                continue;
            }
            BigDecimal subtotal = entry.getValue().stream()
                    .map(this::lineNet).reduce(BigDecimal.ZERO, BigDecimal::add);
            groups.add(new VendorGroup(vendor, entry.getValue(), subtotal));
        }
        if (groups.isEmpty()) return;

        // Largest-remainder allocation in integer cents. Independent per-vendor HALF_UP rounding
        // could otherwise sum to a few cents above the collected total; flooring then handing the
        // leftover cents to the largest fractional remainders keeps the exact-sum guarantee.
        int n = groups.size();
        long[] cents = new long[n];
        BigDecimal[] remainder = new BigDecimal[n];
        BigDecimal sumExact = BigDecimal.ZERO;
        for (int i = 0; i < n; i++) {
            BigDecimal exact = groups.get(i).subtotal().multiply(scale).movePointRight(2);
            BigDecimal floor = exact.setScale(0, RoundingMode.FLOOR);
            cents[i] = floor.longValueExact();
            remainder[i] = exact.subtract(floor);
            sumExact = sumExact.add(exact);
        }
        long sumFloor = 0;
        for (long c : cents) sumFloor += c;
        long leftover = sumExact.setScale(0, RoundingMode.HALF_UP).longValueExact() - sumFloor;
        Integer[] byRemainderDesc = new Integer[n];
        for (int i = 0; i < n; i++) byRemainderDesc[i] = i;
        java.util.Arrays.sort(byRemainderDesc, (a, b) -> remainder[b].compareTo(remainder[a]));
        for (int k = 0; k < leftover && k < n; k++) cents[byRemainderDesc[k]] += 1;

        String currency = order.getCurrency() != null ? order.getCurrency() : "USD";
        for (int i = 0; i < n; i++) {
            VendorGroup g = groups.get(i);
            BigDecimal total = BigDecimal.valueOf(cents[i]).movePointLeft(2);
            BigDecimal allocatedDiscount = g.subtotal().subtract(total).max(BigDecimal.ZERO);

            SubOrder subOrder = new SubOrder();
            subOrder.setOrder(order);
            subOrder.setMarketplaceVendor(g.vendor());
            subOrder.setMarketplaceId(g.vendor().getMarketplace().getId());
            subOrder.setStatus(SubOrderStatus.PENDING);
            subOrder.setSubtotal(g.subtotal());
            subOrder.setVendorDiscountAmount(allocatedDiscount);
            subOrder.setTotalAmount(total);
            subOrder.setCurrency(currency);
            SubOrder saved = subOrderRepository.save(subOrder);

            for (OrderItem item : g.items()) {
                item.setSubOrderId(saved.getId());
            }
        }
    }

    /**
     * Net contribution of a single line to its vendor's sub-order subtotal. {@code unitPrice}
     * is already the promotion-discounted per-unit price (see the pricing map-back in
     * {@code reserveOrder}, where {@code unitPrice = basePrice - perUnitSavings}); the line's
     * {@code discountAmount}/{@code promotionSavings} encode that same savings, so they must
     * NOT be subtracted again here. The net line revenue is simply unitPrice × quantity.
     */
    private BigDecimal lineNet(OrderItem item) {
        return item.getUnitPrice().multiply(BigDecimal.valueOf(item.getQuantity()));
    }

    /**
     * Resolves the company ID to use for the loyalty program for a given set of order items.
     * For standalone orders, uses the first product's company. For marketplace orders, uses the marketplace company.
     */
    private UUID resolveOrderCompanyId(List<OrderItem> items) {
        if (items == null || items.isEmpty()) return null;
        for (OrderItem item : items) {
            if (item.getProduct() != null) {
                // If there's a marketplace context, the marketplace company owns the loyalty program
                if (item.getProduct().getMarketplaceId() != null) {
                    return item.getProduct().getMarketplaceId();
                }
                return item.getProduct().getCompany().getId();
            }
        }
        // Fallback for kit-only or bundle-only carts where item.getProduct() is null.
        // Kit/bundle items set product = null explicitly during order item construction.
        for (OrderItem item : items) {
            if (item.getKit() != null && item.getKit().getCompany() != null) {
                return item.getKit().getCompany().getId();
            }
            if (item.getBundle() != null && item.getBundle().getCompany() != null) {
                return item.getBundle().getCompany().getId();
            }
        }
        return null;
    }

    /**
     * Computes and persists a {@link CommissionRecord} for each sub-order on a just-paid
     * marketplace order. Each sub-order is processed in its own {@code REQUIRES_NEW} transaction
     * ({@link #recordOneSubOrderCommission}) so the record and the vendor-balance credit either
     * both commit or both roll back — a failure can never leave a CommissionRecord without its
     * matching pending-balance credit. Per-sub-order failures are logged but do not abort the
     * surrounding payment-confirmation transaction.
     */
    private void recordSubOrderCommission(Order order) {
        Instant paidAt = order.getPaidAt();
        for (SubOrder subOrder : subOrderRepository.findAllByOrderId(order.getId())) {
            try {
                self().recordOneSubOrderCommission(subOrder.getId(), paidAt, order.getId());
            } catch (Exception e) {
                log.warn("[COMMISSION] Failed to record commission for sub_order {} on order {}: {}",
                        subOrder.getId(), order.getId(), e.getMessage());
            }
        }
    }

    /**
     * Records commission for a single sub-order atomically: sub-order snapshot, CommissionRecord,
     * and the VendorBalance pending credit all commit together (or roll back together) in a
     * dedicated transaction. Idempotent — if a CommissionRecord already exists for the sub-order
     * (unique per {@code sub_order_id}) the method returns without re-crediting the balance.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordOneSubOrderCommission(UUID subOrderId, Instant paidAt, UUID orderId) {
        if (commissionRecordRepository.findBySubOrderId(subOrderId).isPresent()) {
            return; // already processed — do not credit the vendor balance a second time
        }
        SubOrder subOrder = subOrderRepository.findById(subOrderId)
                .orElseThrow(() -> new ResourceNotFoundException("SubOrder not found: " + subOrderId));
        subOrder.setPaidAt(paidAt);

        CommissionEngine.CommissionResult result = commissionEngine.compute(subOrder);
        subOrder.setCommissionAmount(result.commissionAmount());
        subOrder.setNetVendorAmount(result.netVendorAmount());
        subOrderRepository.save(subOrder);

        CommissionRecord record = new CommissionRecord();
        record.setSubOrder(subOrder);
        record.setVendorId(subOrder.getMarketplaceVendor().getId());
        record.setMarketplaceId(subOrder.getMarketplaceId());
        record.setCommissionRate(result.commissionRate());
        record.setGrossAmount(result.grossAmount());
        record.setCommissionAmount(result.commissionAmount());
        record.setNetVendorAmount(result.netVendorAmount());
        record.setCurrency(result.currency());
        commissionRecordRepository.save(record);

        // Credit VendorBalance.pendingCents (hold period releases via scheduler).
        // R2-H5: clamp netVendor to >= 0. If a refund cycle pushes the engine to
        // return a negative net (refund > commission), we DO NOT debit the vendor's
        // balance via this path — the refund's own compensation pipeline handles
        // balance adjustments. Persisting a negative pending would silently put
        // the vendor in the red.
        long pendingCents = Math.max(0L, result.netVendorAmount()
                .multiply(BigDecimal.valueOf(100)).longValue());
        long grossCents = Math.max(0L, result.grossAmount()
                .multiply(BigDecimal.valueOf(100)).longValue());
        long commissionCents = Math.max(0L, result.commissionAmount()
                .multiply(BigDecimal.valueOf(100)).longValue());
        if (result.netVendorAmount().signum() < 0) {
            log.warn("[COMMISSION] Negative netVendor {} for sub_order {} on order {} — capping at 0; refund accounting must handle the debit",
                    result.netVendorAmount(), subOrderId, orderId);
        }
        vendorBalanceRepository.upsertPending(
                subOrder.getMarketplaceVendor().getId(),
                pendingCents, grossCents, commissionCents, result.currency());
    }

    private void publishOrderWebhookEvent(Order order, WebhookEventType eventType) {
        // Guard for test/wiring contexts where the optional collaborator was not set. In production
        // it is @Autowired (required) via setter — see setOutboundWebhookEventPublisher — so a missing
        // bean fails fast at startup; this guard only matters when the setter is never invoked.
        if (outboundWebhookEventPublisher == null) return;
        try {
            UUID companyId = resolveOrderCompanyId(order.getItems());
            if (companyId == null) {
                log.warn("Skipping outbound webhook event type={} orderId={}: could not resolve a company from order items",
                        eventType, order.getId());
                return;
            }
            // Single timestamp so the payload's occurredAt matches the event record's occurredAt.
            Instant occurredAt = Instant.now();
            // LinkedHashMap for stable, deterministic key ordering in the serialized payload.
            java.util.Map<String, Object> payloadMap = new java.util.LinkedHashMap<>();
            payloadMap.put("eventType", eventType.name());
            payloadMap.put("orderId", order.getId().toString());
            payloadMap.put("companyId", companyId.toString());
            payloadMap.put("status", order.getStatus().name());
            payloadMap.put("occurredAt", occurredAt.toString());
            String payload = objectMapper.writeValueAsString(payloadMap);
            outboundWebhookEventPublisher.publish(new OutboundWebhookEvent(
                    UUID.randomUUID(), eventType, companyId, order.getId(), null, payload, occurredAt));
        } catch (Exception e) {
            log.warn("Failed to build outbound webhook event type={} orderId={}: {}", eventType, order.getId(), e.getMessage());
        }
    }
}
