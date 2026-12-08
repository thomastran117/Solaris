package backend.integration.payments;

import backend.integration.AbstractIntegrationIT;
import backend.models.core.Order;
import backend.models.core.User;
import backend.models.enums.OrderStatus;
import backend.models.enums.UserTier;
import backend.repositories.OrderRepository;
import backend.services.intf.payments.PaymentService;
import backend.services.intf.payments.PaymentService.PaymentIntentResult;
import com.stripe.Stripe;
import com.stripe.net.Webhook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * #104 — Stripe webhook delivery: signatures, duplicates, ordering and lost events. Payloads are
 * signed with the test secret and parsed by the real Stripe SDK; only the API calls are stubbed.
 */
@TestPropertySource(properties = "app.stripe.premium.webhook-secret=whsec_premium_dummy")
class StripeWebhookIT extends AbstractIntegrationIT {

    private static final String ORDERS = "/orders/webhook/stripe";
    private static final String PREMIUM = "/premium/webhook";
    private static final Map<String, String> SECRETS =
            Map.of(ORDERS, "whsec_dummy", PREMIUM, "whsec_premium_dummy");

    @MockitoSpyBean private PaymentService paymentService;

    @Autowired private OrderRepository orderRepository;

    private String intentId;
    private UUID orderId;

    @BeforeEach
    void setUp() {
        intentId = "pi_" + UUID.randomUUID().toString().replace("-", "");
        Order order = new Order();
        order.setUser(createActiveUser("buyer-" + UUID.randomUUID() + "@example.com", "Password1!"));
        order.setStatus(OrderStatus.RESERVED);
        order.setCurrency("usd");
        order.setTotalAmount(new BigDecimal("25.00"));
        order.setPaymentIntentId(intentId);
        orderId = orderRepository.save(order).getId();
        doReturn(succeededIntent()).when(paymentService).retrievePaymentIntent(anyString());
    }

    @Test
    void shouldRejectAnEventWithABadSignature() throws Exception {
        String payload = intentEvent("evt_1", "payment_intent.succeeded", Stripe.API_VERSION);

        int status = mockMvc.perform(post(ORDERS)
                        .header("Stripe-Signature", signature(payload, "whsec_wrong"))
                        .contentType("application/json").content(payload))
                .andReturn().getResponse().getStatus();

        assertEquals(400, status);
        assertEquals(OrderStatus.RESERVED, orderStatus());
        verify(paymentService, never()).retrievePaymentIntent(anyString());
    }

    @Test
    void shouldProcessAReplayedEventOnce() throws Exception {
        String payload = intentEvent("evt_1", "payment_intent.succeeded", Stripe.API_VERSION);

        assertEquals(200, deliver(ORDERS, payload));
        assertEquals(200, deliver(ORDERS, payload));

        assertEquals(OrderStatus.PAID, orderStatus());
        verify(paymentService, times(1)).retrievePaymentIntent(intentId);
    }

    /** The SDK refuses to parse an event from another API version, which used to drop the payment. */
    @Test
    void shouldMarkPaidWhenTheEventUsesAnotherApiVersion() throws Exception {
        assertEquals(200, deliver(ORDERS, intentEvent("evt_1", "payment_intent.succeeded", "2020-08-27")));

        assertEquals(OrderStatus.PAID, orderStatus());
    }

    @Test
    void shouldAskStripeToRetryWhenTheEventHasNoObjectId() throws Exception {
        String payload = """
                {"id":"evt_1","object":"event","api_version":"%s","type":"payment_intent.succeeded",
                 "data":{"object":{"object":"payment_intent"}}}""".formatted(Stripe.API_VERSION);

        assertTrue(deliver(ORDERS, payload) >= 400);
        assertEquals(OrderStatus.RESERVED, orderStatus());
    }

    @Test
    void shouldProcessTheRetryWhenTheFirstDeliveryFailed() throws Exception {
        doThrow(new IllegalStateException("Stripe is down")).doReturn(succeededIntent())
                .when(paymentService).retrievePaymentIntent(anyString());
        String payload = intentEvent("evt_1", "payment_intent.succeeded", Stripe.API_VERSION);

        assertEquals(500, deliver(ORDERS, payload));
        assertEquals(OrderStatus.RESERVED, orderStatus());

        assertEquals(200, deliver(ORDERS, payload));
        assertEquals(OrderStatus.PAID, orderStatus());
    }

    /**
     * A duplicate that arrives mid-processing must not be acknowledged: if the first delivery then
     * crashed, Stripe would never send the event again.
     */
    @Test
    void shouldNotAcknowledgeADuplicateWhileTheFirstDeliveryIsRunning() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        doAnswer(inv -> {
            started.countDown();
            finish.await(30, TimeUnit.SECONDS);
            return succeededIntent();
        }).when(paymentService).retrievePaymentIntent(anyString());
        String payload = intentEvent("evt_1", "payment_intent.succeeded", Stripe.API_VERSION);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Integer> first = pool.submit(() -> deliver(ORDERS, payload));
            assertTrue(started.await(30, TimeUnit.SECONDS));
            assertEquals(409, deliver(ORDERS, payload));
            finish.countDown();
            assertEquals(200, first.get(30, TimeUnit.SECONDS));
        } finally {
            finish.countDown();
            pool.shutdownNow();
        }
        assertEquals(200, deliver(ORDERS, payload));
        assertEquals(OrderStatus.PAID, orderStatus());
        verify(paymentService, times(1)).retrievePaymentIntent(intentId);
    }

    /** The first delivery died mid-way, leaving its claim behind. */
    @Test
    void shouldTakeOverAnEventWhoseProcessingCrashed() throws Exception {
        String payload = intentEvent("evt_1", "payment_intent.succeeded", Stripe.API_VERSION);
        jdbcTemplate.update("""
                insert into stripe_webhook_events
                    (id, endpoint, event_id, event_type, status, attempts, claim_token, lease_expires_at, received_at)
                values (gen_random_uuid(), 'ORDERS', 'evt_1', 'payment_intent.succeeded', 'PROCESSING', 1,
                        gen_random_uuid(), now() + interval '1 minute', now())""");
        assertEquals(409, deliver(ORDERS, payload));

        jdbcTemplate.update("update stripe_webhook_events set lease_expires_at = now() - interval '1 second'");
        assertEquals(200, deliver(ORDERS, payload));
        assertEquals(OrderStatus.PAID, orderStatus());
    }

    @Test
    void shouldRecordWhichOrderAnEventBelongsTo() throws Exception {
        deliver(ORDERS, intentEvent("evt_1", "payment_intent.succeeded", Stripe.API_VERSION));

        assertEquals(orderId, jdbcTemplate.queryForObject(
                "select order_id from stripe_webhook_events where event_id = 'evt_1' and status = 'DONE'", UUID.class));
    }

    @Test
    void shouldStayPaidWhenAnOlderFailureArrivesLate() throws Exception {
        deliver(ORDERS, intentEvent("evt_2", "payment_intent.succeeded", Stripe.API_VERSION));

        assertEquals(200, deliver(ORDERS, intentEvent("evt_1", "payment_intent.payment_failed", Stripe.API_VERSION)));
        assertEquals(OrderStatus.PAID, orderStatus());
    }

    /** Stripe sends one event, with one id, to every endpoint subscribed to its type. */
    @Test
    void shouldProcessTheSameEventOnBothEndpoints() throws Exception {
        User member = premiumMember();
        String payload = subscriptionDeleted("evt_shared");

        assertEquals(200, deliver(ORDERS, payload));
        assertEquals(200, deliver(PREMIUM, payload));

        assertEquals(UserTier.FREE, userRepository.findById(member.getId()).orElseThrow().getTier());
    }

    @Test
    void shouldProcessThePremiumRetryWhenTheFirstDeliveryFailed() throws Exception {
        User member = premiumMember();
        doThrow(new IllegalStateException("Stripe is down"))
                .doReturn(new PaymentService.SubscriptionResult("sub_1", "cus_1", "canceled", null, null, null, null, null))
                .when(paymentService).retrieveSubscription("sub_1");
        String payload = subscriptionDeleted("evt_1").replace("subscription.deleted", "subscription.updated");

        assertEquals(500, deliver(PREMIUM, payload));
        assertEquals(200, deliver(PREMIUM, payload));

        assertEquals(UserTier.FREE, userRepository.findById(member.getId()).orElseThrow().getTier());
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private PaymentIntentResult succeededIntent() {
        return new PaymentIntentResult(intentId, intentId + "_secret", 2500L, "usd", "succeeded", null);
    }

    private User premiumMember() {
        User member = createActiveUser("member-" + UUID.randomUUID() + "@example.com", "Password1!");
        member.setTier(UserTier.PREMIUM);
        member.setPremiumStripeSubscriptionId("sub_1");
        return userRepository.save(member);
    }

    private String intentEvent(String eventId, String type, String apiVersion) {
        return """
                {"id":"%s","object":"event","api_version":"%s","type":"%s",
                 "data":{"object":{"id":"%s","object":"payment_intent","amount":2500,"currency":"usd"}}}"""
                .formatted(eventId, apiVersion, type, intentId);
    }

    private String subscriptionDeleted(String eventId) {
        return """
                {"id":"%s","object":"event","api_version":"%s","type":"customer.subscription.deleted",
                 "data":{"object":{"id":"sub_1","object":"subscription","status":"canceled"}}}"""
                .formatted(eventId, Stripe.API_VERSION);
    }

    private int deliver(String endpoint, String payload) throws Exception {
        return mockMvc.perform(post(endpoint)
                        .header("Stripe-Signature", signature(payload, SECRETS.get(endpoint)))
                        .contentType("application/json").content(payload))
                .andReturn().getResponse().getStatus();
    }

    private static String signature(String payload, String secret) throws Exception {
        long timestamp = System.currentTimeMillis() / 1000;
        return "t=" + timestamp + ",v1="
                + Webhook.Util.computeHmacSha256(secret, timestamp + "." + payload);
    }

    private OrderStatus orderStatus() {
        return orderRepository.findById(orderId).orElseThrow().getStatus();
    }
}
