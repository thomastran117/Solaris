package backend.integration.orders;

import backend.exceptions.http.BadRequestException;
import backend.integration.AbstractIntegrationIT;
import backend.models.core.Company;
import backend.models.core.InventoryLocation;
import backend.models.core.LocationStock;
import backend.models.core.Order;
import backend.models.core.OrderItem;
import backend.models.core.OrderKitSelection;
import backend.models.core.Product;
import backend.models.core.ProductKit;
import backend.models.core.User;
import backend.models.enums.CancellationReason;
import backend.models.enums.OrderStatus;
import backend.models.enums.ProductStatus;
import backend.repositories.CompanyRepository;
import backend.repositories.InventoryLocationRepository;
import backend.repositories.LocationStockRepository;
import backend.repositories.OrderRepository;
import backend.repositories.ProductKitRepository;
import backend.repositories.ProductRepository;
import backend.services.impl.orders.OrderCompensationScheduler;
import backend.services.impl.orders.OrderServiceImpl;
import backend.services.intf.payments.PaymentService;
import backend.services.intf.payments.PaymentService.PaymentIntentResult;
import backend.services.intf.payments.PaymentService.RefundResult;
import backend.services.intf.payments.PaymentService.WebhookEvent;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * #104 — keeps the charge at Stripe, the order status and the stock count in step, against real
 * PostgreSQL. {@link PaymentService} is a small in-memory Stripe: it remembers each intent's
 * status and, like Stripe, refuses to cancel one that has succeeded or is processing.
 */
class OrderPaymentLifecycleIT extends AbstractIntegrationIT {

    private static final int INITIAL_STOCK = 10;

    @MockitoBean private PaymentService paymentService;

    @Autowired private OrderRepository orderRepository;
    @Autowired private CompanyRepository companyRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductKitRepository kitRepository;
    @Autowired private InventoryLocationRepository locationRepository;
    @Autowired private LocationStockRepository locationStockRepository;
    @Autowired private OrderCompensationScheduler scheduler;
    @Autowired private OrderServiceImpl orderService;

    private final Map<String, PaymentIntentResult> intents = new ConcurrentHashMap<>();

    private User buyer;
    private Product product;

    @BeforeEach
    void setUp() {
        when(paymentService.createPaymentIntent(anyLong(), anyString(), any(), any())).thenAnswer(inv -> {
            String id = "pi_" + UUID.randomUUID();
            PaymentIntentResult pi = new PaymentIntentResult(id, id + "_secret", inv.getArgument(0),
                    inv.<String>getArgument(1).toLowerCase(), "requires_payment_method", null);
            intents.put(id, pi);
            return pi;
        });
        when(paymentService.retrievePaymentIntent(anyString()))
                .thenAnswer(inv -> intents.get(inv.<String>getArgument(0)));
        when(paymentService.cancelPaymentIntent(anyString())).thenAnswer(inv -> {
            String id = inv.getArgument(0);
            String current = intents.get(id).status();
            if (current.equals("succeeded") || current.equals("processing")) {
                throw new BadRequestException("You cannot cancel this PaymentIntent because it has a status of " + current);
            }
            return setIntentStatus(id, "canceled");
        });
        when(paymentService.refundPayment(anyString(), any())).thenAnswer(inv -> new RefundResult(
                "re_" + UUID.randomUUID(), inv.getArgument(1) != null ? inv.<Long>getArgument(1) : 0L,
                "usd", "succeeded", inv.getArgument(0)));

        buyer = createActiveUser("buyer-" + UUID.randomUUID() + "@example.com", "Password1!");
        User merchant = createActiveUser("merchant-" + UUID.randomUUID() + "@example.com", "Password1!");
        Company company = new Company();
        company.setOwner(merchant);
        company.setName("Lifecycle Co " + UUID.randomUUID());
        company = companyRepository.save(company);

        product = new Product();
        product.setCompany(company);
        product.setName("Lifecycle Widget");
        product.setPrice(new BigDecimal("25.00"));
        product.setStock(INITIAL_STOCK);
        product.setStatus(ProductStatus.ACTIVE);
        product.setPurchasable(true);
        product.setListed(true);
        product = productRepository.save(product);
    }

    // ── payment_intent.succeeded ──────────────────────────────────────────────

    @Test
    void shouldPersistPaidWhenPaymentSucceeds() throws Exception {
        Order order = placeOrder(2);
        assertEquals(INITIAL_STOCK - 2, stock());

        pay(order);

        Order paid = reload(order);
        assertEquals(OrderStatus.PAID, paid.getStatus());
        assertNotNull(paid.getPaidAt());
        assertEquals(INITIAL_STOCK - 2, stock());
    }

    @Test
    void shouldIgnoreSecondSuccessEventForTheSamePayment() throws Exception {
        Order order = placeOrder(1);
        pay(order);
        pay(order);

        assertEquals(OrderStatus.PAID, reload(order).getStatus());
        assertEquals(1, historyCount(order, "Payment confirmed"));
        verify(paymentService, never()).refundPayment(anyString(), any());
    }

    @Test
    void shouldRefundOnceWhenPaymentArrivesForAnExpiredOrder() throws Exception {
        Order order = placeOrder(2);
        expireHold(order);
        scheduler.compensateStaleOrders();
        assertEquals(OrderStatus.FAILED, reload(order).getStatus());

        pay(order);
        pay(order);

        assertEquals(OrderStatus.FAILED, reload(order).getStatus());
        assertEquals(INITIAL_STOCK, stock());
        verify(paymentService, times(1)).refundPayment(eq(order.getPaymentIntentId()), any());
    }

    @Test
    void shouldNotFulfilAndRefundWhenPaidAmountDiffersFromOrderTotal() throws Exception {
        Order order = placeOrder(2);
        PaymentIntentResult pi = intents.get(order.getPaymentIntentId());
        intents.put(pi.id(), new PaymentIntentResult(pi.id(), pi.clientSecret(), 100L, pi.currency(), pi.status(), null));

        pay(order);

        assertEquals(OrderStatus.FAILED, reload(order).getStatus());
        assertEquals(INITIAL_STOCK, stock());
        verify(paymentService, times(1)).refundPayment(eq(order.getPaymentIntentId()), any());
    }

    // ── payment_intent.payment_failed ─────────────────────────────────────────

    /** A declined card leaves the same intent payable, so the stock must stay held for a retry. */
    @Test
    void shouldKeepOrderPayableAfterADeclineAndThenAcceptTheRetry() throws Exception {
        Order order = placeOrder(2);

        webhook("payment_intent.payment_failed", order.getPaymentIntentId());

        assertEquals(OrderStatus.RESERVED, reload(order).getStatus());
        assertEquals(INITIAL_STOCK - 2, stock());

        pay(order);
        assertEquals(OrderStatus.PAID, reload(order).getStatus());
        assertEquals(INITIAL_STOCK - 2, stock());
    }

    @Test
    void shouldIgnoreLateFailureEventOnceTheOrderHasMovedOn() throws Exception {
        Order order = placeOrder(2);
        jdbcTemplate.update("update orders set status = 'SHIPPED', paid_at = now() where id = ?", order.getId());

        webhook("payment_intent.payment_failed", order.getPaymentIntentId());

        assertEquals(OrderStatus.SHIPPED, reload(order).getStatus());
        assertEquals(INITIAL_STOCK - 2, stock());
    }

    // ── Reconciliation ────────────────────────────────────────────────────────

    @Test
    void shouldFindAPaymentWhoseWebhookNeverArrived() throws Exception {
        Order paid = placeOrder(2);
        Order unpaid = placeOrder(1);
        setIntentStatus(paid.getPaymentIntentId(), "succeeded");

        scheduler.reconcilePayments();
        assertEquals(OrderStatus.RESERVED, reload(paid).getStatus(), "too recent: the webhook may still arrive");

        jdbcTemplate.update("update orders set created_at = now() - interval '6 minutes'");
        scheduler.reconcilePayments();

        assertEquals(OrderStatus.PAID, reload(paid).getStatus());
        assertEquals(OrderStatus.RESERVED, reload(unpaid).getStatus());
        assertEquals(INITIAL_STOCK - 3, stock());
    }

    // ── Expiry ────────────────────────────────────────────────────────────────

    @Test
    void shouldReleaseStockOnceWhenAnUnpaidHoldExpires() throws Exception {
        Order order = placeOrder(3);
        expireHold(order);

        scheduler.compensateStaleOrders();
        scheduler.compensateStaleOrders();

        Order expired = reload(order);
        assertEquals(OrderStatus.FAILED, expired.getStatus());
        assertEquals(CancellationReason.STALE_TIMEOUT, expired.getCancellationReason());
        assertEquals(INITIAL_STOCK, stock());
        assertEquals("canceled", intents.get(order.getPaymentIntentId()).status());
    }

    /** The webhook never arrived, but Stripe has the money: the order must be honoured. */
    @Test
    void shouldMarkPaidInsteadOfExpiringWhenStripeAlreadyCollected() throws Exception {
        Order order = placeOrder(3);
        setIntentStatus(order.getPaymentIntentId(), "succeeded");
        expireHold(order);

        scheduler.compensateStaleOrders();

        assertEquals(OrderStatus.PAID, reload(order).getStatus());
        assertEquals(INITIAL_STOCK - 3, stock());
    }

    @Test
    void shouldKeepHoldingStockWhileThePaymentIsProcessing() throws Exception {
        Order order = placeOrder(3);
        setIntentStatus(order.getPaymentIntentId(), "processing");
        expireHold(order);

        scheduler.compensateStaleOrders();

        assertEquals(OrderStatus.RESERVED, reload(order).getStatus());
        assertEquals(INITIAL_STOCK - 3, stock());
    }

    /** The scheduler listed the order, then a merchant approved it and its hold was renewed. */
    @Test
    void shouldNotCloseAnOrderWhoseHoldWasRenewedAfterTheScan() throws Exception {
        Order order = placeOrder(3);

        orderService.expireUnpaidOrder(order.getId());

        assertEquals(OrderStatus.RESERVED, reload(order).getStatus());
        assertEquals(INITIAL_STOCK - 3, stock());
        verify(paymentService, never()).cancelPaymentIntent(anyString());
    }

    /** Stock drawn from two locations must go back to the two it came from. */
    @Test
    void shouldRestoreEachLocationWhenAnOrderWasSplitAcrossLocations() throws Exception {
        LocationStock a = locationStock("WH-A", 3);
        LocationStock b = locationStock("WH-B", 2);
        Order order = placeOrder(4);
        assertEquals(1, stockAt(a) + stockAt(b));

        expireHold(order);
        scheduler.compensateStaleOrders();

        assertEquals(3, stockAt(a));
        assertEquals(2, stockAt(b));
        assertEquals(INITIAL_STOCK, stock());
    }

    @Test
    void shouldReleaseStockWhenARiskReviewIsNeverDecided() throws Exception {
        Order order = placeOrder(2);
        jdbcTemplate.update("update orders set status = 'UNDER_REVIEW', payment_intent_id = null where id = ?",
                order.getId());

        scheduler.compensateStaleOrders();
        assertEquals(OrderStatus.UNDER_REVIEW, reload(order).getStatus());

        expireHold(order);
        scheduler.compensateStaleOrders();
        assertEquals(OrderStatus.FAILED, reload(order).getStatus());
        assertEquals(INITIAL_STOCK, stock());
    }

    // ── Cancel ────────────────────────────────────────────────────────────────

    /** A kit line has no product of its own, which the inventory audit row used to require. */
    @Test
    void shouldRestoreComponentsWhenAKitOrderIsCancelled() throws Exception {
        ProductKit kit = new ProductKit();
        kit.setCompany(product.getCompany());
        kit.setName("Starter kit");
        kit = kitRepository.save(kit);

        Order order = new Order();
        order.setUser(buyer);
        order.setStatus(OrderStatus.PAID);
        order.setTotalAmount(new BigDecimal("50.00"));
        OrderItem item = new OrderItem();
        item.setOrder(order);
        item.setKit(kit);
        item.setKitName(kit.getName());
        item.setProductName(kit.getName());
        item.setQuantity(1);
        item.setUnitPrice(new BigDecimal("50.00"));
        OrderKitSelection selection = new OrderKitSelection();
        selection.setOrderItem(item);
        selection.setSlotName("Widget");
        selection.setProduct(product);
        selection.setProductName(product.getName());
        selection.setQuantity(2);
        selection.setUnitPrice(new BigDecimal("25.00"));
        item.setKitSelections(new ArrayList<>(List.of(selection)));
        order.setItems(new ArrayList<>(List.of(item)));
        order = orderRepository.save(order);

        cancel(order, buyer, 200);

        assertEquals(OrderStatus.CANCELLED, reload(order).getStatus());
        assertEquals(INITIAL_STOCK + 2, stock());
    }

    @Test
    void shouldVoidThePaymentAndRestoreStockWhenBuyerCancelsAnUnpaidOrder() throws Exception {
        Order order = placeOrder(2);

        cancel(order, buyer, 200);

        assertEquals(OrderStatus.CANCELLED, reload(order).getStatus());
        assertEquals("canceled", intents.get(order.getPaymentIntentId()).status());
        assertEquals(INITIAL_STOCK, stock());
        verify(paymentService, never()).refundPayment(anyString(), any());
    }

    /** Cancel racing a successful charge: the buyer gets the cancellation and the money back. */
    @Test
    void shouldRefundWhenBuyerCancelsAfterStripeCollectedButBeforeTheWebhook() throws Exception {
        Order order = placeOrder(2);
        setIntentStatus(order.getPaymentIntentId(), "succeeded");

        cancel(order, buyer, 200);

        assertEquals(OrderStatus.CANCELLED, reload(order).getStatus());
        assertEquals(INITIAL_STOCK, stock());
        verify(paymentService, times(1)).refundPayment(order.getPaymentIntentId(), null); // everything collected

        // The delayed webhook must not trigger a second refund.
        webhook("payment_intent.succeeded", order.getPaymentIntentId());
        verify(paymentService, times(1)).refundPayment(anyString(), any());
    }

    @Test
    void shouldRejectCancelWhileThePaymentIsProcessing() throws Exception {
        Order order = placeOrder(2);
        setIntentStatus(order.getPaymentIntentId(), "processing");

        cancel(order, buyer, 409);

        assertEquals(OrderStatus.RESERVED, reload(order).getStatus());
        assertEquals(INITIAL_STOCK - 2, stock());
    }

    @Test
    void shouldNotTouchThePaymentWhenAnotherUserTriesToCancel() throws Exception {
        Order order = placeOrder(2);
        User stranger = createActiveUser("stranger-" + UUID.randomUUID() + "@example.com", "Password1!");

        cancel(order, stranger, 404);

        assertEquals(OrderStatus.RESERVED, reload(order).getStatus());
        verify(paymentService, never()).cancelPaymentIntent(anyString());
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private Order placeOrder(int quantity) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", List.of(Map.of("productId", product.getId(), "quantity", quantity)));
        body.put("currency", "USD");
        body.put("shipRecipientName", "Grace Hopper");
        body.put("shipStreet", "1 Compiler Lane");
        body.put("shipCity", "Arlington");
        body.put("shipState", "VA");
        body.put("shipPostalCode", "22201");
        body.put("shipCountry", "US");
        String json = mockMvc.perform(post("/orders")
                        .header("Authorization", bearer(accessTokenFor(buyer)))
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(withCheckoutTotals(buyer, body))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        JsonNode data = objectMapper.readTree(json).get("data");
        return orderRepository.findById(UUID.fromString(data.get("id").asText())).orElseThrow();
    }

    private void cancel(Order order, User actor, int expectedStatus) throws Exception {
        mockMvc.perform(post("/orders/" + order.getId() + "/cancel")
                        .header("Authorization", bearer(accessTokenFor(actor))))
                .andExpect(status().is(expectedStatus));
    }

    private void pay(Order order) throws Exception {
        setIntentStatus(order.getPaymentIntentId(), "succeeded");
        webhook("payment_intent.succeeded", order.getPaymentIntentId());
    }

    /** Every call is a distinct event id, so nothing here leans on the event-level dedup. */
    private void webhook(String type, String paymentIntentId) throws Exception {
        when(paymentService.constructWebhookEvent(anyString(), anyString())).thenReturn(
                new WebhookEvent("evt_" + UUID.randomUUID(), type, paymentIntentId, "payment_intent", Map.of()));
        mockMvc.perform(post("/orders/webhook/stripe")
                        .header("Stripe-Signature", "sig")
                        .contentType("application/json")
                        .content("{}"))
                .andExpect(status().isOk());
    }

    private PaymentIntentResult setIntentStatus(String id, String status) {
        return intents.compute(id, (k, pi) -> new PaymentIntentResult(
                pi.id(), pi.clientSecret(), pi.amountInCents(), pi.currency(), status, pi.customerId()));
    }

    private void expireHold(Order order) {
        jdbcTemplate.update("update orders set reservation_expires_at = now() - interval '1 minute' where id = ?", order.getId());
    }

    private Order reload(Order order) {
        return orderRepository.findById(order.getId()).orElseThrow();
    }

    private int stock() {
        return productRepository.findById(product.getId()).orElseThrow().getStock();
    }

    private int stockAt(LocationStock ls) {
        return locationStockRepository.findById(ls.getId()).orElseThrow().getStock();
    }

    private int historyCount(Order order, String note) {
        return jdbcTemplate.queryForObject(
                "select count(*) from order_status_history where order_id = ? and note = ?",
                Integer.class, order.getId(), note);
    }

    private LocationStock locationStock(String code, int quantity) {
        InventoryLocation location = new InventoryLocation();
        location.setCompany(product.getCompany());
        location.setName(code);
        location.setCode(code);
        location = locationRepository.save(location);
        LocationStock ls = new LocationStock();
        ls.setLocation(location);
        ls.setProduct(product);
        ls.setStock(quantity);
        return locationStockRepository.save(ls);
    }
}
