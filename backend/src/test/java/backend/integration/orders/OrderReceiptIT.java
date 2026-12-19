package backend.integration.orders;

import backend.events.email.EmailEvent;
import backend.integration.AbstractIntegrationIT;
import backend.models.core.Company;
import backend.models.core.Product;
import backend.models.core.User;
import backend.models.enums.ProductStatus;
import backend.repositories.CompanyRepository;
import backend.repositories.OrderRepository;
import backend.repositories.ProductRepository;
import backend.services.impl.orders.OrderCompensationScheduler;
import backend.services.impl.orders.OrderEmailRelay;
import backend.services.intf.payments.PaymentService;
import backend.services.intf.payments.PaymentService.PaymentIntentResult;
import backend.services.intf.payments.PaymentService.RefundResult;
import backend.services.intf.payments.PaymentService.WebhookEvent;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** #105 — one receipt, after payment, and a payment status decided by the server. */
class OrderReceiptIT extends AbstractIntegrationIT {

    @MockitoBean private PaymentService paymentService;
    @MockitoBean private KafkaTemplate<String, Object> kafkaTemplate;

    @Autowired private OrderEmailRelay relay;
    @Autowired private OrderCompensationScheduler compensationScheduler;
    @Autowired private OrderRepository orderRepository;
    @Autowired private CompanyRepository companyRepository;
    @Autowired private ProductRepository productRepository;

    private User buyer;
    private Product product;

    @BeforeEach
    void setUp() {
        when(paymentService.createPaymentIntent(anyLong(), anyString(), any(), any())).thenAnswer(inv -> {
            String id = "pi_" + UUID.randomUUID();
            return new PaymentIntentResult(id, id + "_secret", inv.getArgument(0), inv.getArgument(1),
                    "requires_payment_method", null);
        });
        doReturn(CompletableFuture.completedFuture(null)).when(kafkaTemplate).send(anyString(), anyString(), any());
        buyer = createActiveUser("receipt-buyer@example.com", "Password1!");
        Company company = new Company();
        company.setOwner(createActiveUser("receipt-merchant@example.com", "Password1!"));
        company.setName("Receipt Co");
        company = companyRepository.save(company);
        product = new Product();
        product.setCompany(company);
        product.setName("Lamp");
        product.setPrice(new BigDecimal("40.00"));
        product.setStock(10);
        product.setStatus(ProductStatus.ACTIVE);
        product.setPurchasable(true);
        product.setListed(true);
        product = productRepository.save(product);
    }

    @Test
    void theReceiptIsSentOnceAfterPayment() throws Exception {
        UUID orderId = placeOrder();
        assertEquals("PENDING", status(orderId).get("status").asText());
        assertEquals("NONE", status(orderId).get("receipt").asText());
        verify(emailService, never()).sendOrderReceiptEmail(any(), any(), any());

        pay(orderId);
        pay(orderId); // redelivered
        assertEquals(1, receiptRows(orderId));
        assertEquals("PENDING", status(orderId).get("receipt").asText());

        assertEquals(1, relay.relay());
        assertEquals(0, relay.relay());
        EmailEvent.OrderReceiptEmail receipt = sentReceipt();
        assertEquals("receipt-buyer@example.com", receipt.toEmail());
        assertEquals(orderId, receipt.order().getId());
        assertNull(receipt.guestOrderToken());
        assertEquals("SENT", status(orderId).get("receipt").asText());
    }

    @Test
    void aReceiptThatCouldNotBeHandedToKafkaIsSentLater() throws Exception {
        UUID orderId = placeOrder();
        pay(orderId);
        doReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")))
                .doReturn(CompletableFuture.completedFuture(null))
                .when(kafkaTemplate).send(anyString(), anyString(), any());

        assertEquals(0, relay.relay());
        assertEquals("PENDING", status(orderId).get("receipt").asText());
        assertEquals(0, relay.relay(), "backed off");

        jdbcTemplate.update("update order_email_outbox set next_attempt_at = now()");
        assertEquals(1, relay.relay());
        assertEquals("SENT", status(orderId).get("receipt").asText());
    }

    /**
     * Kafka took the receipt but the relay's transaction rolled back, so it is published again. Both
     * copies carry the same delivery key, which the email worker sends once.
     */
    @Test
    void aRepublishedReceiptKeepsItsDeliveryKey() throws Exception {
        UUID orderId = placeOrder();
        pay(orderId);
        assertEquals(1, relay.relay());
        String first = sentReceipt().deliveryKey();

        jdbcTemplate.update("update order_email_outbox set sent_at = null where order_id = ?", orderId);
        assertEquals(1, relay.relay());

        assertEquals("order-email:" + orderId + ":RECEIPT", first);
        assertEquals(first, sentReceipt().deliveryKey());
    }

    /** Paid and then cancelled: the money counts as returned only once the refund has gone through. */
    @Test
    void aCancelledOrderIsRefundedOnlyOnceTheRefundSucceeds() throws Exception {
        UUID orderId = placeOrder();
        pay(orderId);
        doThrow(new IllegalStateException("stripe down")).when(paymentService).refundPayment(anyString(), any());
        doThrow(new IllegalStateException("stripe down"))
                .when(paymentService).refundPayment(anyString(), any(), nullable(String.class));

        assertEquals(200, mockMvc.perform(post("/orders/" + orderId + "/cancel")
                .header("Authorization", bearer(accessTokenFor(buyer)))
                .header("User-Agent", TEST_USER_AGENT)).andReturn().getResponse().getStatus());
        assertEquals("REFUND_PENDING", status(orderId).get("status").asText());

        doAnswer(inv -> new RefundResult("re_1", 4000, "usd", "succeeded", inv.getArgument(0)))
                .when(paymentService).refundPayment(anyString(), any());
        doAnswer(inv -> new RefundResult("re_1", 4000, "usd", "succeeded", inv.getArgument(0)))
                .when(paymentService).refundPayment(anyString(), any(), nullable(String.class));
        compensationScheduler.retryFailedCompensations();

        assertEquals("REFUNDED", status(orderId).get("status").asText());
    }

    /** The webhook never arrived: asking for the status records the payment. */
    @Test
    void aCollectedPaymentIsRecordedWhenTheStatusIsAskedFor() throws Exception {
        UUID orderId = placeOrder();
        stripeSays(orderId, "processing");
        assertEquals("PROCESSING", status(orderId).get("status").asText());

        stripeSays(orderId, "succeeded");
        JsonNode status = status(orderId);

        assertEquals("SUCCEEDED", status.get("status").asText());
        assertEquals("PAID", status.get("orderStatus").asText());
        assertEquals("PENDING", status.get("receipt").asText());
        assertNull(status.get("holdExpiresAt").textValue());
    }

    @Test
    void aDeclinedCardCanBeTriedAgain_andAnExpiredHoldSaysSo() throws Exception {
        UUID orderId = placeOrder();
        String intentId = intentOf(orderId);
        webhook("payment_intent.payment_failed", intentId);
        stripeSays(orderId, "requires_payment_method");

        JsonNode status = status(orderId);
        assertEquals("FAILED_RETRYABLE", status.get("status").asText());
        assertNotNull(status.get("holdExpiresAt").textValue());

        jdbcTemplate.update("update orders set status = 'FAILED', cancellation_reason = 'STALE_TIMEOUT' where id = ?", orderId);
        assertEquals("EXPIRED", status(orderId).get("status").asText());
    }

    @Test
    void onlyTheBuyerCanAsk() throws Exception {
        UUID orderId = placeOrder();
        User stranger = createActiveUser("receipt-stranger@example.com", "Password1!");

        assertEquals(404, mockMvc.perform(get("/orders/" + orderId + "/payment-status")
                .header("Authorization", bearer(accessTokenFor(stranger)))
                .header("User-Agent", TEST_USER_AGENT)).andReturn().getResponse().getStatus());
        assertEquals(401, mockMvc.perform(get("/orders/" + orderId + "/payment-status")
                .header("User-Agent", TEST_USER_AGENT)).andReturn().getResponse().getStatus());
    }

    /** The queue holds no secret: the guest's link is made when the email is sent. */
    @Test
    void aGuestsReceiptCarriesAFreshOrderLink() throws Exception {
        MockHttpServletResponse placed = mockMvc.perform(post("/guest/orders")
                        .header("User-Agent", TEST_USER_AGENT)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(Map.of(
                                "contactEmail", "guest@example.com", "captcha", "test-captcha",
                                "order", withCheckoutTotals(null, body())))))
                .andReturn().getResponse();
        assertEquals(201, placed.getStatus(), placed.getContentAsString());
        JsonNode guest = objectMapper.readTree(placed.getContentAsString()).get("data");
        UUID orderId = UUID.fromString(guest.at("/order/id").asText());
        assertEquals(404, guestCall(get("/guest/orders/" + orderId + "/payment-status"), "wrong").getStatus());

        pay(orderId);
        relay.relay();

        EmailEvent.OrderReceiptEmail receipt = sentReceipt();
        assertEquals("guest@example.com", receipt.toEmail());
        JsonNode status = objectMapper.readTree(guestCall(get("/guest/orders/" + orderId + "/payment-status"),
                receipt.guestOrderToken()).getContentAsString()).get("data");
        assertEquals("SUCCEEDED", status.get("status").asText());
        assertEquals("SENT", status.get("receipt").asText());
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private Map<String, Object> body() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", List.of(Map.of("productId", product.getId(), "quantity", 1)));
        body.put("currency", "USD");
        body.put("shipRecipientName", "Grace Hopper");
        body.put("shipStreet", "1 Compiler Lane");
        body.put("shipCity", "Arlington");
        body.put("shipState", "VA");
        body.put("shipPostalCode", "22201");
        body.put("shipCountry", "US");
        return body;
    }

    private UUID placeOrder() throws Exception {
        MockHttpServletResponse response = mockMvc.perform(post("/orders")
                        .header("Authorization", bearer(accessTokenFor(buyer)))
                        .header("User-Agent", TEST_USER_AGENT)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(withCheckoutTotals(buyer, body()))))
                .andReturn().getResponse();
        assertEquals(201, response.getStatus(), response.getContentAsString());
        return UUID.fromString(objectMapper.readTree(response.getContentAsString()).at("/data/id").asText());
    }

    private String intentOf(UUID orderId) {
        return orderRepository.findById(orderId).orElseThrow().getPaymentIntentId();
    }

    private void stripeSays(UUID orderId, String stripeStatus) {
        String intentId = intentOf(orderId);
        when(paymentService.retrievePaymentIntent(intentId))
                .thenReturn(new PaymentIntentResult(intentId, "secret", 4000, "usd", stripeStatus, null));
    }

    private void pay(UUID orderId) throws Exception {
        stripeSays(orderId, "succeeded");
        webhook("payment_intent.succeeded", intentOf(orderId));
    }

    private void webhook(String type, String intentId) throws Exception {
        when(paymentService.constructWebhookEvent(anyString(), anyString())).thenReturn(
                new WebhookEvent("evt_" + UUID.randomUUID(), type, intentId, "payment_intent", Map.of()));
        assertEquals(200, mockMvc.perform(post("/orders/webhook/stripe").header("Stripe-Signature", "sig")
                .contentType("application/json").content("{}")).andReturn().getResponse().getStatus());
    }

    private JsonNode status(UUID orderId) throws Exception {
        MockHttpServletResponse response = mockMvc.perform(get("/orders/" + orderId + "/payment-status")
                        .header("Authorization", bearer(accessTokenFor(buyer)))
                        .header("User-Agent", TEST_USER_AGENT))
                .andReturn().getResponse();
        assertEquals(200, response.getStatus(), response.getContentAsString());
        return objectMapper.readTree(response.getContentAsString()).get("data");
    }

    private MockHttpServletResponse guestCall(MockHttpServletRequestBuilder request, String token) throws Exception {
        return mockMvc.perform(request.header("User-Agent", TEST_USER_AGENT).header("X-Order-Token", token))
                .andReturn().getResponse();
    }

    private int receiptRows(UUID orderId) {
        return jdbcTemplate.queryForObject(
                "select count(*) from order_email_outbox where order_id = ? and type = 'RECEIPT'", Integer.class, orderId);
    }

    private EmailEvent.OrderReceiptEmail sentReceipt() {
        ArgumentCaptor<Object> sent = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate, org.mockito.Mockito.atLeastOnce()).send(eq("email-events"), anyString(), sent.capture());
        return sent.getAllValues().stream()
                .filter(EmailEvent.OrderReceiptEmail.class::isInstance)
                .map(EmailEvent.OrderReceiptEmail.class::cast)
                .reduce((first, second) -> second)
                .orElseThrow();
    }
}
