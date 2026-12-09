package backend.integration.orders;

import backend.configurations.environment.RiskProperties;
import backend.integration.AbstractIntegrationIT;
import backend.models.core.Company;
import backend.models.core.Coupon;
import backend.models.core.LoyaltyPolicy;
import backend.models.core.Order;
import backend.models.core.Product;
import backend.models.core.PromotionRule;
import backend.models.core.User;
import backend.models.enums.DiscountStatus;
import backend.models.enums.DiscountType;
import backend.models.enums.OrderStatus;
import backend.models.enums.ProductStatus;
import backend.models.enums.ProductType;
import backend.models.enums.PromotionRuleType;
import backend.models.enums.RiskMode;
import backend.repositories.CompanyRepository;
import backend.repositories.CouponRepository;
import backend.repositories.LoyaltyAccountRepository;
import backend.repositories.LoyaltyPolicyRepository;
import backend.repositories.OrderRepository;
import backend.repositories.ProductRepository;
import backend.repositories.PromotionRuleRepository;
import backend.services.intf.auth.OneTimeTokenService;
import backend.services.intf.payments.PaymentService;
import backend.services.intf.payments.PaymentService.PaymentIntentResult;
import backend.services.intf.payments.PaymentService.WebhookEvent;
import backend.services.intf.pricing.RiskEngine;
import backend.services.risk.RiskAssessmentResult;
import backend.utils.GuestUsers;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** #98 — ordering without an account. */
class GuestCheckoutIT extends AbstractIntegrationIT {

    private static final int INITIAL_STOCK = 10;
    private static final String EMAIL = "grace@example.com";

    @MockitoBean private PaymentService paymentService;
    @MockitoSpyBean private RiskEngine riskEngine;

    @Autowired private OrderRepository orderRepository;
    @Autowired private CompanyRepository companyRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private CouponRepository couponRepository;
    @Autowired private PromotionRuleRepository ruleRepository;
    @Autowired private LoyaltyPolicyRepository policyRepository;
    @Autowired private LoyaltyAccountRepository accountRepository;
    @Autowired private OneTimeTokenService oneTimeTokens;
    @Autowired private RiskProperties riskProperties;

    private Company company;
    private Product product;

    @BeforeEach
    void setUp() {
        when(paymentService.createPaymentIntent(anyLong(), anyString(), any(), any())).thenAnswer(inv -> {
            String id = "pi_" + UUID.randomUUID();
            return new PaymentIntentResult(id, id + "_secret", inv.getArgument(0), inv.getArgument(1),
                    "requires_payment_method", null);
        });
        company = new Company();
        company.setOwner(createActiveUser("guest-merchant@example.com", "Password1!"));
        company.setName("Guest Co");
        company = companyRepository.save(company);
        product = product(ProductType.STANDARD);
    }

    /** The same email as an account must not attach the order to it, or show it there. */
    @Test
    void aGuestOrderIsSeparateFromAnAccountWithTheSameEmail() throws Exception {
        User account = createActiveUser(EMAIL, "Password1!");

        JsonNode guest = created(place("Grace@Example.com", key(), body()));
        UUID orderId = orderId(guest);

        Order order = orderRepository.findById(orderId).orElseThrow();
        assertEquals(EMAIL, order.getContactEmail());
        assertFalse(account.getId().toString().equals(guest.at("/order/userId").asText()));
        JsonNode history = data(mockMvc.perform(get("/orders").header("User-Agent", TEST_USER_AGENT)
                .header("Authorization", bearer(accessTokenFor(account)))).andReturn().getResponse());
        assertEquals(0, history.size());
        verify(emailService).sendGuestOrderLinkEmail(EMAIL, orderId, guest.get("accessToken").asText());
        assertEquals(100.00, data(call(get("/guest/orders/" + orderId), guest)).get("totalAmount").asDouble());
    }

    /** All answered exactly like an order that does not exist. */
    @Test
    void onlyTheOrdersOwnValidTokenGivesAccess() throws Exception {
        JsonNode mine = created(place(EMAIL, key(), body()));
        JsonNode other = created(place("other@example.com", key(), body()));
        UUID orderId = orderId(mine);

        assertEquals(404, call(get("/guest/orders/" + orderId), other).getStatus());
        assertEquals(404, call(post("/guest/orders/" + orderId + "/cancel"), other).getStatus());
        assertEquals(404, call(get("/guest/orders/" + orderId + "/returns"), other).getStatus());
        assertEquals(404, call(get("/guest/orders/" + orderId), null).getStatus());
        assertEquals(404, call(get("/guest/orders/" + UUID.randomUUID()), mine).getStatus());
        assertEquals(200, call(get("/guest/orders/" + orderId), mine).getStatus());

        jdbcTemplate.update("update guest_order_tokens set expires_at = now() - interval '1 minute'");
        assertEquals(404, call(get("/guest/orders/" + orderId), mine).getStatus());
        assertEquals(0, jdbcTemplate.queryForObject("select count(*) from guest_order_tokens where token_hash = ?",
                Integer.class, mine.get("accessToken").asText()), "only the hash is stored");
    }

    @Test
    void repeatingTheRequestReturnsTheSameOrderEvenWithAUsedCaptcha() throws Exception {
        String key = key();
        Map<String, Object> body = body();
        JsonNode first = created(place(EMAIL, key, body));
        when(captchaService.verify(any(), any())).thenReturn(false);

        MockHttpServletResponse again = place(EMAIL, key, body);

        assertEquals(200, again.getStatus(), again.getContentAsString());
        assertEquals(orderId(first), orderId(data(again)));
        assertEquals(200, call(get("/guest/orders/" + orderId(first)), data(again)).getStatus());
        assertEquals(INITIAL_STOCK - 1, stock());

        Map<String, Object> different = new LinkedHashMap<>(body);
        different.put("shipCity", "Elsewhere");
        assertEquals(409, place(EMAIL, key, different).getStatus());
        assertEquals(400, place(EMAIL, "short", body).getStatus());
        assertEquals(400, place(EMAIL, null, body).getStatus());
    }

    @Test
    void aRefusedOrderLeavesNothingBehind() throws Exception {
        long users = userRepository.count();
        Map<String, Object> body = body();
        body.put("expectedTotalCents", 1);

        assertEquals(409, place(EMAIL, key(), body).getStatus());
        when(captchaService.verify(any(), any())).thenReturn(false);
        var refused = place(EMAIL, key(), body());
        assertEquals(400, refused.getStatus());
        // Clients tell a refused captcha from other bad requests by its code.
        assertTrue(refused.getContentAsString().contains("\"CAPTCHA_REJECTED\""));

        assertEquals(users, userRepository.count());
        assertEquals(0, orderRepository.count());
        assertEquals(INITIAL_STOCK, stock());
    }

    @Test
    void aGuestCanCancel() throws Exception {
        JsonNode guest = created(place(EMAIL, key(), body()));

        assertEquals(200, call(post("/guest/orders/" + orderId(guest) + "/cancel"), guest).getStatus());

        assertEquals(OrderStatus.CANCELLED, orderRepository.findById(orderId(guest)).orElseThrow().getStatus());
        assertEquals(INITIAL_STOCK, stock());
    }

    @Test
    void benefitsThatNeedAnAccountAreRefused() throws Exception {
        coupon("ONCEEACH", 1);
        coupon("ANYONE", null);

        assertEquals(400, place("a@example.com", key(), checkout(Map.of("couponCode", "ONCEEACH"))).getStatus());
        assertEquals(400, place("b@example.com", key(), checkout(Map.of("useStoreCredit", true))).getStatus());
        assertEquals(400, place("c@example.com", key(), checkout(Map.of("loyaltyPointsToRedeem", 100))).getStatus());
        assertEquals(400, place("d@example.com", key(), checkout(Map.of("items",
                List.of(Map.of("productId", product(ProductType.GIFT_CARD).getId(), "quantity", 1))))).getStatus());
        assertEquals(50.00, created(place("e@example.com", key(), checkout(Map.of("couponCode", "ANYONE"))))
                .at("/order/totalAmount").asDouble());
    }

    /** Otherwise a guest could use a once-per-customer promotion with every order. */
    @Test
    void promotionsLimitedPerCustomerDoNotApply() throws Exception {
        PromotionRule rule = new PromotionRule();
        rule.setCompany(company);
        rule.setName("Once each");
        rule.setRuleType(PromotionRuleType.PERCENTAGE_OFF);
        rule.setConfigJson("{\"percent\":50,\"appliesTo\":\"LINE\"}");
        rule.setStatus(DiscountStatus.ACTIVE);
        rule.setMaxUsesPerUser(1);
        ruleRepository.save(rule);

        assertEquals(100.00, created(place(EMAIL, key(), body())).at("/order/totalAmount").asDouble());
    }

    @Test
    void ordersPerEmailAreLimited() throws Exception {
        for (int i = 0; i < 5; i++) {
            created(place(EMAIL, key(), body()));
        }
        assertEquals(429, place(EMAIL, key(), body()).getStatus());
    }

    @Test
    void aNewLinkGoesOnlyToTheOrdersOwnAddress() throws Exception {
        UUID orderId = orderId(created(place(EMAIL, key(), body())));
        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);

        assertEquals(202, resend(orderId, "someone@example.com").getStatus());
        assertEquals(202, resend(UUID.randomUUID(), EMAIL).getStatus());
        verify(emailService, never()).sendGuestOrderLinkEmail(eq("someone@example.com"), any(), any());

        assertEquals(202, resend(orderId, " GRACE@example.com".trim()).getStatus());
        verify(emailService, times(2)).sendGuestOrderLinkEmail(eq(EMAIL), eq(orderId), token.capture());
        JsonNode access = objectMapper.valueToTree(Map.of("accessToken", token.getValue()));
        assertEquals(200, call(get("/guest/orders/" + orderId), access).getStatus());
    }

    /** The guest's users row is gone after the 428, so the confirmation is tied to the email. */
    @Test
    void emailConfirmationIsTiedToTheContactEmail() throws Exception {
        RiskMode before = riskProperties.getMode();
        riskProperties.setMode(RiskMode.ENFORCE);
        try {
            doReturn(RiskAssessmentResult.verify(50, List.of(), List.of())).when(riskEngine).assess(any());
            Map<String, Object> body = body();
            assertEquals(428, place(EMAIL, key(), body).getStatus());

            body.put("riskVerificationToken", confirmation("other@example.com"));
            assertEquals(428, place(EMAIL, key(), body).getStatus());

            body.put("riskVerificationToken", confirmation(EMAIL));
            created(place(EMAIL, key(), body));
        } finally {
            riskProperties.setMode(before);
        }
    }

    /** Card testing must add up across a guest's orders, as it does across an account's. */
    @Test
    void failedPaymentsCountAgainstTheContactEmailAndAddress() throws Exception {
        UUID orderId = orderId(created(place(EMAIL, key(), body())));
        String intentId = orderRepository.findById(orderId).orElseThrow().getPaymentIntentId();
        when(paymentService.constructWebhookEvent(anyString(), anyString())).thenReturn(new WebhookEvent(
                "evt_" + UUID.randomUUID(), "payment_intent.payment_failed", intentId, "payment_intent", Map.of()));

        mockMvc.perform(post("/orders/webhook/stripe").header("Stripe-Signature", "sig")
                .contentType("application/json").content("{}"));

        Map<String, Object> attempt = jdbcTemplate.queryForMap(
                "select user_id, ip from failed_payment_attempts where order_id = ?", orderId);
        assertEquals(GuestUsers.riskSubject(EMAIL), attempt.get("user_id"));
        assertEquals("127.0.0.1", attempt.get("ip"));
    }

    @Test
    void payingEarnsNoPoints() throws Exception {
        LoyaltyPolicy policy = new LoyaltyPolicy();
        policy.setCompanyId(company.getId());
        policy.setName("Points");
        policyRepository.save(policy);
        UUID orderId = orderId(created(place(EMAIL, key(), body())));
        String intentId = orderRepository.findById(orderId).orElseThrow().getPaymentIntentId();
        when(paymentService.retrievePaymentIntent(intentId))
                .thenReturn(new PaymentIntentResult(intentId, "secret", 10000, "usd", "succeeded", null));
        when(paymentService.constructWebhookEvent(anyString(), anyString())).thenReturn(new WebhookEvent(
                "evt_" + UUID.randomUUID(), "payment_intent.succeeded", intentId, "payment_intent", Map.of()));

        mockMvc.perform(post("/orders/webhook/stripe").header("Stripe-Signature", "sig")
                .contentType("application/json").content("{}"));

        assertEquals(OrderStatus.PAID, orderRepository.findById(orderId).orElseThrow().getStatus());
        assertEquals(0, accountRepository.count());
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static String key() {
        return UUID.randomUUID().toString();
    }

    private String confirmation(String email) {
        return oneTimeTokens.issue(OneTimeTokenService.EMAIL_VERIFICATION, GuestUsers.riskSubject(email).toString(), 600);
    }

    private Product product(ProductType type) {
        Product p = new Product();
        p.setCompany(company);
        p.setName("Product " + type);
        p.setPrice(new BigDecimal("100.00"));
        p.setStock(INITIAL_STOCK);
        p.setStatus(ProductStatus.ACTIVE);
        p.setPurchasable(true);
        p.setListed(true);
        p.setProductType(type);
        return productRepository.save(p);
    }

    private void coupon(String code, Integer maxUsesPerUser) {
        Coupon coupon = new Coupon();
        coupon.setCompany(company);
        coupon.setCode(code);
        coupon.setName(code);
        coupon.setType(DiscountType.PERCENTAGE);
        coupon.setValue(new BigDecimal("50"));
        coupon.setMaxUsesPerUser(maxUsesPerUser);
        couponRepository.save(coupon);
    }

    private Map<String, Object> body() throws Exception {
        return checkout(Map.of());
    }

    private Map<String, Object> checkout(Map<String, Object> changes) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", List.of(Map.of("productId", product.getId(), "quantity", 1)));
        body.put("currency", "USD");
        body.put("shipRecipientName", "Grace Hopper");
        body.put("shipStreet", "1 Compiler Lane");
        body.put("shipCity", "Arlington");
        body.put("shipState", "VA");
        body.put("shipPostalCode", "22201");
        body.put("shipCountry", "US");
        body.putAll(changes);
        return withCheckoutTotals(null, body);
    }

    private MockHttpServletResponse place(String email, String key, Map<String, Object> order) throws Exception {
        MockHttpServletRequestBuilder request = post("/guest/orders")
                .header("User-Agent", TEST_USER_AGENT)
                .contentType("application/json")
                .content(objectMapper.writeValueAsString(
                        Map.of("contactEmail", email, "captcha", "test-captcha", "order", order)));
        if (key != null) request.header("Idempotency-Key", key);
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private MockHttpServletResponse resend(UUID orderId, String email) throws Exception {
        return mockMvc.perform(post("/guest/orders/resend-link")
                        .header("User-Agent", TEST_USER_AGENT)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(
                                Map.of("orderId", orderId, "contactEmail", email, "captcha", "test-captcha"))))
                .andReturn().getResponse();
    }

    private MockHttpServletResponse call(MockHttpServletRequestBuilder request, JsonNode guest) throws Exception {
        if (guest != null) request.header("X-Order-Token", guest.get("accessToken").asText());
        return mockMvc.perform(request.header("User-Agent", TEST_USER_AGENT)).andReturn().getResponse();
    }

    private JsonNode created(MockHttpServletResponse response) throws Exception {
        assertEquals(201, response.getStatus(), response.getContentAsString());
        return data(response);
    }

    private JsonNode data(MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString()).get("data");
    }

    private static UUID orderId(JsonNode guest) {
        return UUID.fromString(guest.at("/order/id").asText());
    }

    private int stock() {
        return productRepository.findById(product.getId()).orElseThrow().getStock();
    }
}
