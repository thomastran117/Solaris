package backend.integration.orders;

import backend.exceptions.http.InternalServerErrorException;
import backend.integration.AbstractIntegrationIT;
import backend.models.core.Company;
import backend.models.core.Order;
import backend.models.core.Product;
import backend.models.core.User;
import backend.models.enums.OrderStatus;
import backend.models.enums.ProductStatus;
import backend.repositories.CompanyRepository;
import backend.repositories.OrderRepository;
import backend.repositories.ProductRepository;
import backend.services.intf.payments.PaymentService;
import backend.services.intf.payments.PaymentService.PaymentIntentResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** #104 — one {@code Idempotency-Key} means one order, one payment intent and one stock decrement. */
class OrderIdempotencyIT extends AbstractIntegrationIT {

    private static final int INITIAL_STOCK = 10;

    @MockitoBean private PaymentService paymentService;

    @Autowired private OrderRepository orderRepository;
    @Autowired private CompanyRepository companyRepository;
    @Autowired private ProductRepository productRepository;

    /** Like Stripe's own idempotency key, repeating the call for one order returns the same intent. */
    private final Map<String, PaymentIntentResult> intentsByOrder = new ConcurrentHashMap<>();

    private User buyer;
    private Product product;

    @BeforeEach
    void setUp() {
        when(paymentService.createPaymentIntent(anyLong(), anyString(), any(), any()))
                .thenAnswer(inv -> createIntent(inv.getArgument(0), inv.getArgument(1), inv.getArgument(3)));

        buyer = createActiveUser("buyer-" + UUID.randomUUID() + "@example.com", "Password1!");
        Company company = new Company();
        company.setOwner(createActiveUser("merchant-" + UUID.randomUUID() + "@example.com", "Password1!"));
        company.setName("Idempotency Co " + UUID.randomUUID());
        company = companyRepository.save(company);

        product = new Product();
        product.setCompany(company);
        product.setName("Idempotent Widget");
        product.setPrice(new BigDecimal("25.00"));
        product.setStock(INITIAL_STOCK);
        product.setStatus(ProductStatus.ACTIVE);
        product.setPurchasable(true);
        product.setListed(true);
        product = productRepository.save(product);
    }

    @Test
    void shouldReturnTheSameOrderWhenTheRequestIsRepeated() throws Exception {
        MockHttpServletResponse first = submit(buyer, "key-1", 2);
        MockHttpServletResponse second = submit(buyer, "key-1", 2);

        assertEquals(201, first.getStatus());
        assertEquals(200, second.getStatus());
        assertEquals(orderId(first), orderId(second));
        assertOneOrderHolding(2);
    }

    /** The record must live in PostgreSQL: a Redis restart may not turn a retry into a second order. */
    @Test
    void shouldReturnTheSameOrderAfterRedisIsWiped() throws Exception {
        MockHttpServletResponse first = submit(buyer, "key-1", 2);
        stringRedisTemplate.execute((RedisCallback<Void>) conn -> {
            conn.serverCommands().flushAll();
            return null;
        });

        assertEquals(orderId(first), orderId(submit(buyer, "key-1", 2)));
        assertOneOrderHolding(2);
    }

    @Test
    void shouldRejectAKeyReusedForADifferentCart() throws Exception {
        submit(buyer, "key-1", 2);

        assertEquals(409, submit(buyer, "key-1", 3).getStatus());
        assertOneOrderHolding(2);
    }

    @Test
    void shouldKeepTheSameKeySeparateBetweenBuyers() throws Exception {
        User other = createActiveUser("other-" + UUID.randomUUID() + "@example.com", "Password1!");

        UUID mine = orderId(submit(buyer, "key-1", 1));
        UUID theirs = orderId(submit(other, "key-1", 1));

        assertNotEquals(mine, theirs);
        assertEquals(INITIAL_STOCK - 2, stock());
    }

    @Test
    void shouldCreateOneOrderWhenTheSameRequestIsSentConcurrently() throws Exception {
        int requests = 4;
        ExecutorService pool = Executors.newFixedThreadPool(requests);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<MockHttpServletResponse>> results = new java.util.ArrayList<>();
            for (int i = 0; i < requests; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return submit(buyer, "key-1", 2);
                }));
            }
            start.countDown();
            Set<UUID> ids = new java.util.HashSet<>();
            for (Future<MockHttpServletResponse> result : results) {
                ids.add(orderId(result.get(30, TimeUnit.SECONDS)));
            }
            assertEquals(1, ids.size());
        } finally {
            pool.shutdownNow();
        }
        assertOneOrderHolding(2);
        assertEquals(1, intentsByOrder.size());
    }

    /** The server died after reserving the stock and before the payment intent was saved. */
    @Test
    void shouldFinishAnInterruptedCheckoutWhenTheRequestIsRepeated() throws Exception {
        UUID id = orderId(submit(buyer, "key-1", 2));
        jdbcTemplate.update("update orders set payment_intent_id = null, payment_client_secret = null where id = ?", id);

        MockHttpServletResponse retry = submit(buyer, "key-1", 2);

        assertEquals(200, retry.getStatus());
        assertEquals(id, orderId(retry));
        assertNotNull(orderRepository.findById(id).orElseThrow().getPaymentIntentId());
        assertOneOrderHolding(2);
    }

    /** Nothing was charged and the stock went back, so the same key must be free to try again. */
    @Test
    void shouldAllowANewAttemptAfterPaymentSetupFailed() throws Exception {
        doThrow(new InternalServerErrorException())
                .doAnswer(inv -> createIntent(inv.getArgument(0), inv.getArgument(1), inv.getArgument(3)))
                .when(paymentService).createPaymentIntent(anyLong(), anyString(), any(), any());

        assertEquals(500, submit(buyer, "key-1", 2).getStatus());
        assertEquals(INITIAL_STOCK, stock());

        MockHttpServletResponse retry = submit(buyer, "key-1", 2);
        assertEquals(201, retry.getStatus());
        assertEquals(OrderStatus.RESERVED, orderRepository.findById(orderId(retry)).orElseThrow().getStatus());
        assertEquals(INITIAL_STOCK - 2, stock());
    }

    @Test
    void shouldAllowANewAttemptAfterTheRequestWasRejected() throws Exception {
        assertEquals(409, submit(buyer, "key-1", INITIAL_STOCK + 1).getStatus());
        jdbcTemplate.update("update products set stock = ? where id = ?", INITIAL_STOCK + 1, product.getId());

        assertEquals(201, submit(buyer, "key-1", INITIAL_STOCK + 1).getStatus());
        assertEquals(0, stock());
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private PaymentIntentResult createIntent(long amount, String currency, Map<String, String> metadata) {
        return intentsByOrder.computeIfAbsent(metadata.get("order_id"), orderId -> {
            String id = "pi_" + orderId;
            return new PaymentIntentResult(id, id + "_secret", amount, currency.toLowerCase(),
                    "requires_payment_method", null);
        });
    }

    private MockHttpServletResponse submit(User user, String key, int quantity) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", List.of(Map.of("productId", product.getId(), "quantity", quantity)));
        body.put("currency", "USD");
        body.put("shipRecipientName", "Grace Hopper");
        body.put("shipStreet", "1 Compiler Lane");
        body.put("shipCity", "Arlington");
        body.put("shipState", "VA");
        body.put("shipPostalCode", "22201");
        body.put("shipCountry", "US");
        return mockMvc.perform(post("/orders")
                        .header("Authorization", bearer(accessTokenFor(user)))
                        .header("Idempotency-Key", key)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(withCheckoutTotals(user, body))))
                .andReturn().getResponse();
    }

    private UUID orderId(MockHttpServletResponse response) throws Exception {
        String body = response.getContentAsString();
        assertEquals(2, response.getStatus() / 100, body);
        return UUID.fromString(objectMapper.readTree(body).get("data").get("id").asText());
    }

    private void assertOneOrderHolding(int quantity) {
        List<Order> orders = orderRepository.findAll();
        assertEquals(1, orders.size());
        assertEquals(INITIAL_STOCK - quantity, stock());
    }

    private int stock() {
        return productRepository.findById(product.getId()).orElseThrow().getStock();
    }
}
