package backend.integration.shipping;

import backend.dtos.shipping.ShippingRate;
import backend.integration.AbstractIntegrationIT;
import backend.models.core.Company;
import backend.models.core.Coupon;
import backend.models.core.InventoryLocation;
import backend.models.core.Order;
import backend.models.core.Product;
import backend.models.core.PromotionRule;
import backend.models.core.User;
import backend.models.enums.DiscountStatus;
import backend.models.enums.DiscountType;
import backend.models.enums.LocationType;
import backend.models.enums.OrderStatus;
import backend.models.enums.ProductStatus;
import backend.models.enums.ProductType;
import backend.models.enums.PromotionRuleType;
import backend.repositories.CompanyRepository;
import backend.repositories.CouponRepository;
import backend.repositories.InventoryLocationRepository;
import backend.repositories.OrderRepository;
import backend.repositories.ProductRepository;
import backend.repositories.PromotionRuleRepository;
import backend.services.intf.payments.PaymentService;
import backend.services.intf.payments.PaymentService.PaymentIntentResult;
import backend.services.intf.shipping.ShippingRateService;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** #98 — shipping is chosen before anything is reserved, and the order charges the total that was shown. */
@TestPropertySource(properties = {"app.tax.default-rate=0.10", "app.tax.fallback.shipping-taxable=true"})
class CheckoutShippingIT extends AbstractIntegrationIT {

    private static final int INITIAL_STOCK = 10;

    @MockitoBean private PaymentService paymentService;
    @MockitoBean private ShippingRateService shippingRateService;

    @Autowired private OrderRepository orderRepository;
    @Autowired private CompanyRepository companyRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private CouponRepository couponRepository;
    @Autowired private PromotionRuleRepository ruleRepository;
    @Autowired private InventoryLocationRepository locationRepository;

    private User buyer;
    private Company company;
    private Product product;

    @BeforeEach
    void setUp() {
        when(paymentService.createPaymentIntent(anyLong(), anyString(), any(), any())).thenAnswer(inv -> {
            String id = "pi_" + UUID.randomUUID();
            return new PaymentIntentResult(id, id + "_secret", inv.getArgument(0), inv.getArgument(1),
                    "requires_payment_method", null);
        });
        rates(599);
        buyer = createActiveUser("shipping-buyer@example.com", "Password1!");
        company = new Company();
        company.setOwner(createActiveUser("shipping-merchant@example.com", "Password1!"));
        company.setName("Shipping Co");
        company = companyRepository.save(company);
        product = product("Desk", ProductType.STANDARD);
    }

    @Test
    void chargesItemsShippingAndTaxUpfront() throws Exception {
        Map<String, Object> body = withCheckoutTotals(buyer, delivery(product));
        // (100.00 + 5.99) + 10% tax on both
        assertEquals(11659L, body.get("expectedTotalCents"));

        JsonNode order = created(body);

        assertEquals(116.59, order.get("totalAmount").asDouble());
        assertEquals(599, order.get("shippingCostCents").asLong());
        assertEquals("UPS", order.get("shippingCarrier").asText());
        verify(paymentService).createPaymentIntent(eq(11659L), eq("usd"), any(), any());
        // The items carry their own tax; the rest is tax on shipping.
        assertEquals(10.60, order.get("taxAmount").asDouble());
        assertEquals(10.00, order.at("/items/0/taxAmount").asDouble());
    }

    @Test
    void freeShippingPromotionsNowApply() throws Exception {
        PromotionRule rule = new PromotionRule();
        rule.setCompany(company);
        rule.setName("Free shipping");
        rule.setRuleType(PromotionRuleType.FREE_SHIPPING);
        rule.setConfigJson("{\"requiresAllTargetProducts\":false}");
        rule.setStatus(DiscountStatus.ACTIVE);
        ruleRepository.save(rule);

        JsonNode order = created(withCheckoutTotals(buyer, delivery(product)));

        assertEquals(110.00, order.get("totalAmount").asDouble());
        assertEquals(0, order.get("shippingCostCents").asLong());
    }

    @Test
    void refusesARateThatIsMissingUnknownOrForAnotherOrder() throws Exception {
        Map<String, Object> valid = withCheckoutTotals(buyer, delivery(product));

        assertRefused("SHIPPING_RATE_EXPIRED", with(valid, "shippingQuoteId", null));
        assertRefused("SHIPPING_RATE_EXPIRED", with(valid, "shippingQuoteId", UUID.randomUUID().toString()));
        assertRefused("SHIPPING_RATE_EXPIRED", with(valid, "shippingRateId", "rate_made_up"));
        assertRefused("SHIPPING_RATE_EXPIRED", with(valid, "shipPostalCode", "99950"));
        assertRefused("SHIPPING_RATE_EXPIRED", with(valid, "items",
                List.of(Map.of("productId", product.getId(), "quantity", 9))));

        // Spacing and capitals in the address do not make it another address.
        created(with(valid, "shipStreet", " 1 compiler  lane"));
    }

    @Test
    void refusesATotalTheBuyerDidNotSee() throws Exception {
        Map<String, Object> body = withCheckoutTotals(buyer, delivery(product));
        jdbcTemplate.update("update products set price = 120 where id = ?", product.getId());

        JsonNode error = assertRefused("QUOTE_CHANGED", body);
        // (120.00 + 5.99) + 10%
        assertEquals(13859, error.at("/details/totalCents").asLong());

        assertEquals(400, submit(with(body, "expectedTotalCents", null)).getStatus());
    }

    @Test
    void anOrderThatCostsNothingIsPaidWithoutStripe() throws Exception {
        rates(0);
        coupon("ALLFREE", DiscountType.PERCENTAGE, "100");
        JsonNode order = created(withCheckoutTotals(buyer, with(delivery(product), "couponCode", "ALLFREE")));

        assertEquals("PAID", order.get("status").asText());
        verify(paymentService, never()).createPaymentIntent(anyLong(), anyString(), any(), any());

        mockMvc.perform(post("/orders/" + order.get("id").asText() + "/cancel")
                .header("Authorization", bearer(accessTokenFor(buyer)))
                .header("User-Agent", TEST_USER_AGENT));
        Order cancelled = orderRepository.findById(UUID.fromString(order.get("id").asText())).orElseThrow();
        assertEquals(OrderStatus.CANCELLED, cancelled.getStatus());
        assertNull(cancelled.getPaymentIntentId());
        assertEquals(INITIAL_STOCK, stock());
    }

    @Test
    void refusesATotalTooSmallForStripe() throws Exception {
        rates(0);
        coupon("ALMOST", DiscountType.FIXED_AMOUNT, "99.90");

        assertEquals(400, submit(withCheckoutTotals(buyer, with(delivery(product), "couponCode", "ALMOST"))).getStatus());
        assertEquals(INITIAL_STOCK, stock());
    }

    @Test
    void giftCardsNeedNoShipping() throws Exception {
        Map<String, Object> body = withCheckoutTotals(buyer, delivery(product("Gift card", ProductType.GIFT_CARD)));
        assertNull(body.get("shippingQuoteId"));

        JsonNode order = created(body);

        assertEquals(110.00, order.get("totalAmount").asDouble());
        verify(shippingRateService, never()).getRates(any());
    }

    @Test
    void pickupIsTaxedAtTheStoreAndNeedsNoShipping() throws Exception {
        InventoryLocation store = new InventoryLocation();
        store.setCompany(company);
        store.setName("Store");
        store.setCode("STORE-1");
        store.setType(LocationType.STORE);
        store.setStateProvince("WA");
        store.setPostalCode("98101");
        store.setCountry("US");
        store.setActive(true);
        store = locationRepository.save(store);
        Map<String, Object> pickup = new LinkedHashMap<>();
        pickup.put("items", List.of(Map.of("productId", product.getId(), "quantity", 1)));
        pickup.put("currency", "USD");
        pickup.put("fulfillmentMethod", "PICKUP");
        pickup.put("pickupLocationId", store.getId());

        assertEquals(110.00, created(withCheckoutTotals(buyer, pickup)).get("totalAmount").asDouble());
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private void rates(long cents) {
        when(shippingRateService.getRates(any())).thenReturn(List.of(
                new ShippingRate("rate_ups", "UPS", "Ground", "Ground", 4, cents, "USD"),
                new ShippingRate("rate_usps", "USPS", "Priority", "Priority", 2, cents + 300, "USD")));
    }

    private Product product(String name, ProductType type) {
        Product p = new Product();
        p.setCompany(company);
        p.setName(name);
        p.setPrice(new BigDecimal("100.00"));
        p.setStock(INITIAL_STOCK);
        p.setStatus(ProductStatus.ACTIVE);
        p.setPurchasable(true);
        p.setListed(true);
        p.setProductType(type);
        return productRepository.save(p);
    }

    private void coupon(String code, DiscountType type, String value) {
        Coupon coupon = new Coupon();
        coupon.setCompany(company);
        coupon.setCode(code);
        coupon.setName(code);
        coupon.setType(type);
        coupon.setValue(new BigDecimal(value));
        couponRepository.save(coupon);
    }

    private static Map<String, Object> delivery(Product product) {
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

    private static Map<String, Object> with(Map<String, Object> body, String field, Object value) {
        Map<String, Object> changed = new LinkedHashMap<>(body);
        changed.put(field, value);
        return changed;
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

    /** Nothing may be held or sent to Stripe for a refused order. */
    private JsonNode assertRefused(String code, Map<String, Object> body) throws Exception {
        MockHttpServletResponse response = submit(body);
        assertEquals(409, response.getStatus(), response.getContentAsString());
        JsonNode error = objectMapper.readTree(response.getContentAsString()).get("error");
        assertEquals(code, error.get("code").asText());
        assertEquals(0, orderRepository.count());
        assertEquals(INITIAL_STOCK, stock());
        verify(paymentService, never()).createPaymentIntent(anyLong(), anyString(), any(), any());
        return error;
    }

    private int stock() {
        return productRepository.findById(product.getId()).orElseThrow().getStock();
    }
}
