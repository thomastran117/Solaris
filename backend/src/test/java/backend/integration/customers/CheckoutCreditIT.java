package backend.integration.customers;

import backend.exceptions.http.InternalServerErrorException;
import backend.integration.AbstractIntegrationIT;
import backend.models.core.Company;
import backend.models.core.CustomerCredit;
import backend.models.core.LoyaltyAccount;
import backend.models.core.LoyaltyPolicy;
import backend.models.core.Product;
import backend.models.core.User;
import backend.models.enums.CreditEntryType;
import backend.models.enums.OrderStatus;
import backend.models.enums.ProductStatus;
import backend.models.enums.ProductType;
import backend.models.enums.UserRole;
import backend.models.enums.UserTier;
import backend.repositories.CompanyRepository;
import backend.repositories.CustomerCreditRepository;
import backend.repositories.LoyaltyAccountRepository;
import backend.repositories.LoyaltyPolicyRepository;
import backend.repositories.OrderRepository;
import backend.repositories.ProductRepository;
import backend.services.intf.customers.CustomerCreditService;
import backend.services.intf.payments.PaymentService;
import backend.services.intf.payments.PaymentService.PaymentIntentResult;
import backend.services.intf.payments.PaymentService.RefundResult;
import backend.services.intf.payments.PaymentService.WebhookEvent;
import backend.services.intf.returns.ReturnService;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** #98 — points and store credit pay for orders, and come back exactly once. */
class CheckoutCreditIT extends AbstractIntegrationIT {

    @MockitoBean private PaymentService paymentService;

    @Autowired private OrderRepository orderRepository;
    @Autowired private CompanyRepository companyRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private CustomerCreditRepository creditRepository;
    @Autowired private CustomerCreditService creditService;
    @Autowired private LoyaltyPolicyRepository policyRepository;
    @Autowired private LoyaltyAccountRepository accountRepository;
    @Autowired private ReturnService returnService;

    private User buyer;
    private Company company;
    private Product desk;

    @BeforeEach
    void setUp() {
        when(paymentService.createPaymentIntent(anyLong(), anyString(), any(), any())).thenAnswer(inv -> {
            String id = "pi_" + UUID.randomUUID();
            return new PaymentIntentResult(id, id + "_secret", inv.getArgument(0), inv.getArgument(1),
                    "requires_payment_method", null);
        });
        when(paymentService.refundPayment(anyString(), any())).thenAnswer(inv -> new RefundResult(
                "re_" + UUID.randomUUID(), inv.getArgument(1), "usd", "succeeded", inv.getArgument(0)));
        when(paymentService.refundPayment(anyString(), any(), anyString())).thenAnswer(inv -> new RefundResult(
                "re_" + UUID.randomUUID(), inv.getArgument(1), "usd", "succeeded", inv.getArgument(0)));
        buyer = createActiveUser("credit-buyer@example.com", "Password1!");
        company = company("Credit Co");
        desk = product(company, ProductType.STANDARD);
    }

    @Test
    void creditPaysPartOfTheOrder() throws Exception {
        credit(4000, null);

        JsonNode order = created(withCredit(desk));

        assertEquals(60.00, order.get("totalAmount").asDouble());
        verify(paymentService).createPaymentIntent(eq(6000L), eq("usd"), any(), any());
        assertEquals(0, balance());
    }

    @Test
    void creditCanPayForEverything_andCancellingReturnsIt() throws Exception {
        credit(15000, null);

        JsonNode order = created(withCredit(desk));
        assertEquals("PAID", order.get("status").asText());
        assertEquals(5000, balance());
        verify(paymentService, never()).createPaymentIntent(anyLong(), anyString(), any(), any());

        assertEquals(200, cancel(order));
        assertEquals(15000, balance());
        assertEquals(409, cancel(order));
        assertEquals(15000, balance());
    }

    @Test
    void theCardIsNeverLeftWithAnAmountTooSmallToCharge() throws Exception {
        credit(9980, null);

        assertEquals(0.50, created(withCredit(desk)).get("totalAmount").asDouble());
        assertEquals(30, balance());
    }

    /** The spent part used to stay behind as a negative entry once its credit expired. */
    @Test
    void creditThatExpiresAfterBeingSpentDoesNotMakeTheBalanceNegative() throws Exception {
        credit(3000, Instant.now().plus(Duration.ofDays(1)));
        credit(2000, null);
        created(withCredit(desk));
        assertEquals(0, balance());

        jdbcTemplate.update("update customer_credits set expires_at = now() - interval '1 hour' where expires_at is not null");
        creditService.expireCredits();

        assertEquals(0, creditRepository.sumBalanceByUserId(buyer.getId(), Instant.now()));
    }

    @Test
    void theSameCreditCannotBeSpentTwice() throws Exception {
        credit(4000, null);
        Map<String, Object> body = withCredit(desk);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Integer> statuses = new ArrayList<>();
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return submit(body).getStatus();
                }));
            }
            start.countDown();
            for (Future<Integer> result : results) statuses.add(result.get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, statuses.stream().filter(status -> status == 201).count(), statuses.toString());
        assertEquals(0, creditRepository.sumBalanceByUserId(buyer.getId(), Instant.now()));
    }

    @Test
    void creditComesBackWhenThePaymentCannotBeSetUp() throws Exception {
        credit(4000, null);
        doThrow(new InternalServerErrorException())
                .when(paymentService).createPaymentIntent(anyLong(), anyString(), any(), any());

        assertEquals(500, submit(withCredit(desk)).getStatus());

        assertEquals(4000, balance());
    }

    /** 100.00 paid as 60.00 by card and 40.00 in credit. Two equal refunds must both be paid out. */
    @Test
    void refundsGoBackToTheCardAndTheCreditInProportion() throws Exception {
        credit(4000, null);
        User staff = createActiveUser("credit-staff@example.com", "Password1!");
        staff.setRole(UserRole.SUPPORT);
        userRepository.save(staff);
        UUID orderId = UUID.fromString(created(withCredit(desk)).get("id").asText());
        String intentId = pay(orderId);

        returnService.issuePartialRefund(orderId, 5000, "Scratched", staff.getId());
        assertEquals(2000, balance());
        verify(paymentService).refundPayment(intentId, 3000L);

        returnService.issuePartialRefund(orderId, 5000, "Broken", staff.getId());
        assertEquals(4000, balance());
        verify(paymentService).refundPayment(intentId, 3000L, "return-1");
        assertEquals(6000, orderRepository.findById(orderId).orElseThrow().getRefundedAmountCents());
    }

    /** Different amounts at the same moment: each must be paid out exactly once. */
    @Test
    void concurrentRefundsAreEachPaidOutOnce() throws Exception {
        User staff = createActiveUser("credit-staff2@example.com", "Password1!");
        staff.setRole(UserRole.SUPPORT);
        userRepository.save(staff);
        UUID orderId = UUID.fromString(created(withCheckoutTotals(buyer, delivery(desk))).get("id").asText());
        pay(orderId);
        Map<String, Long> paidOut = new java.util.concurrent.ConcurrentHashMap<>();
        // doAnswer, because when(...) would run the stubs from setUp.
        doAnswer(inv -> payOut(paidOut, inv.getArgument(1), ""))
                .when(paymentService).refundPayment(anyString(), any());
        doAnswer(inv -> payOut(paidOut, inv.getArgument(1), inv.getArgument(2)))
                .when(paymentService).refundPayment(anyString(), any(), anyString());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> results = new ArrayList<>();
            for (long cents : new long[]{1000, 2500}) {
                results.add(pool.submit(() -> {
                    start.await();
                    return returnService.issuePartialRefund(orderId, cents, "Race", staff.getId());
                }));
            }
            start.countDown();
            for (Future<?> result : results) result.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertEquals(3500, paidOut.values().stream().mapToLong(Long::longValue).sum(), paidOut.toString());
        assertEquals(3500, orderRepository.findById(orderId).orElseThrow().getRefundedAmountCents());
    }

    /** Like Stripe: the same amount and key is one refund. Slow enough for the requests to overlap. */
    private static RefundResult payOut(Map<String, Long> paidOut, Long cents, String key) throws InterruptedException {
        Thread.sleep(300);
        paidOut.put(cents + ":" + key, cents);
        return new RefundResult("re_" + cents + key, cents, "usd", "succeeded", "pi");
    }

    // ── Points ────────────────────────────────────────────────────────────────

    /** The program belongs to the first seller; the second seller's desk must stay at full price. */
    @Test
    void pointsOnlyPayForTheirOwnSellersItems() throws Exception {
        points(company, 50_000);
        Product foreign = product(company("Other Co"), ProductType.STANDARD);
        Map<String, Object> cart = delivery(desk, foreign);
        cart.put("loyaltyPointsToRedeem", 10_000);

        JsonNode order = created(withCheckoutTotals(buyer, cart));
        assertEquals(100.00, order.get("totalAmount").asDouble());
        assertEquals(40_000, pointsBalance());

        cart.put("loyaltyPointsToRedeem", 10_001);
        assertEquals(400, submit(withCheckoutTotals(buyer, cart)).getStatus());

        assertEquals(200, cancel(order));
        assertEquals(50_000, pointsBalance());
    }

    // ── Gift cards ────────────────────────────────────────────────────────────

    @Test
    void giftCardsCannotBeBoughtWithCreditOrAtADiscount() throws Exception {
        credit(4000, null);
        buyer.setTier(UserTier.PREMIUM);
        buyer = userRepository.save(buyer);
        Product giftCard = product(company, ProductType.GIFT_CARD);

        assertEquals(400, submit(withCredit(giftCard)).getStatus());
        assertEquals(100.00, created(withCheckoutTotals(buyer, delivery(giftCard))).get("totalAmount").asDouble());
    }

    @Test
    void cancellingAGiftCardOrderVoidsTheCard_unlessItWasUsed() throws Exception {
        Product giftCard = product(company, ProductType.GIFT_CARD);

        JsonNode unused = created(withCheckoutTotals(buyer, delivery(giftCard)));
        pay(UUID.fromString(unused.get("id").asText()));
        assertEquals("ACTIVE", cardStatus(unused));
        assertEquals(200, cancel(unused));
        assertEquals("VOID", cardStatus(unused));

        JsonNode used = created(withCheckoutTotals(buyer, delivery(giftCard)));
        UUID usedId = UUID.fromString(used.get("id").asText());
        pay(usedId);
        jdbcTemplate.update("update gift_cards set status = 'PARTIALLY_USED', remaining_balance_cents = 1 "
                + "where purchased_on_order_id = ?", usedId);
        assertEquals(409, cancel(used));
        assertEquals(OrderStatus.PAID, orderRepository.findById(usedId).orElseThrow().getStatus());
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private Company company(String name) {
        Company c = new Company();
        c.setOwner(createActiveUser("owner-" + UUID.randomUUID() + "@example.com", "Password1!"));
        c.setName(name);
        return companyRepository.save(c);
    }

    private Product product(Company owner, ProductType type) {
        Product p = new Product();
        p.setCompany(owner);
        p.setName("Product " + UUID.randomUUID());
        p.setPrice(new BigDecimal("100.00"));
        p.setStock(50);
        p.setStatus(ProductStatus.ACTIVE);
        p.setPurchasable(true);
        p.setListed(true);
        p.setProductType(type);
        return productRepository.save(p);
    }

    private void credit(long cents, Instant expiresAt) {
        CustomerCredit credit = new CustomerCredit();
        credit.setUser(buyer);
        credit.setAmountCents(cents);
        credit.setType(CreditEntryType.COMPENSATION_ISSUED);
        credit.setExpiresAt(expiresAt);
        creditRepository.save(credit);
    }

    private long balance() {
        return creditService.getSpendableCents(buyer.getId());
    }

    /** One point is worth one cent. */
    private void points(Company program, long points) {
        LoyaltyPolicy policy = new LoyaltyPolicy();
        policy.setCompanyId(program.getId());
        policy.setName("Points");
        policyRepository.save(policy);
        LoyaltyAccount account = new LoyaltyAccount();
        account.setUserId(buyer.getId());
        account.setCompanyId(program.getId());
        account.setPointsBalance(points);
        accountRepository.save(account);
    }

    private long pointsBalance() {
        return accountRepository.findByUserIdAndCompanyId(buyer.getId(), company.getId()).orElseThrow().getPointsBalance();
    }

    private Map<String, Object> withCredit(Product product) throws Exception {
        Map<String, Object> body = delivery(product);
        body.put("useStoreCredit", true);
        return withCheckoutTotals(buyer, body);
    }

    private static Map<String, Object> delivery(Product... products) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Product product : products) {
            items.add(Map.of("productId", product.getId(), "quantity", 1));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("currency", "USD");
        body.put("shipRecipientName", "Grace Hopper");
        body.put("shipStreet", "1 Compiler Lane");
        body.put("shipCity", "Arlington");
        body.put("shipState", "VA");
        body.put("shipPostalCode", "22201");
        body.put("shipCountry", "US");
        return body;
    }

    private MockHttpServletResponse submit(Map<String, Object> body) throws Exception {
        return mockMvc.perform(post("/orders")
                        .header("Authorization", bearer(accessTokenFor(buyer)))
                        .header("User-Agent", TEST_USER_AGENT)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(body)))
                .andReturn().getResponse();
    }

    private JsonNode created(Map<String, Object> body) throws Exception {
        MockHttpServletResponse response = submit(body);
        assertEquals(201, response.getStatus(), response.getContentAsString());
        return objectMapper.readTree(response.getContentAsString()).get("data");
    }

    private int cancel(JsonNode order) throws Exception {
        return mockMvc.perform(post("/orders/" + order.get("id").asText() + "/cancel")
                        .header("Authorization", bearer(accessTokenFor(buyer)))
                        .header("User-Agent", TEST_USER_AGENT))
                .andReturn().getResponse().getStatus();
    }

    /** Delivers the webhook for a collected payment. Returns the payment intent id. */
    private String pay(UUID orderId) throws Exception {
        var order = orderRepository.findById(orderId).orElseThrow();
        String intentId = order.getPaymentIntentId();
        when(paymentService.retrievePaymentIntent(intentId)).thenReturn(new PaymentIntentResult(intentId, "secret",
                order.getTotalAmount().movePointRight(2).longValue(), "usd", "succeeded", null));
        when(paymentService.constructWebhookEvent(anyString(), anyString())).thenReturn(new WebhookEvent(
                "evt_" + UUID.randomUUID(), "payment_intent.succeeded", intentId, "payment_intent", Map.of()));
        assertEquals(200, mockMvc.perform(post("/orders/webhook/stripe")
                .header("Stripe-Signature", "sig").contentType("application/json").content("{}"))
                .andReturn().getResponse().getStatus());
        return intentId;
    }

    private String cardStatus(JsonNode order) {
        return jdbcTemplate.queryForObject("select status from gift_cards where purchased_on_order_id = ?",
                String.class, UUID.fromString(order.get("id").asText()));
    }
}
