package backend.integration.products;

import backend.integration.AbstractIntegrationIT;
import backend.models.core.BundleItem;
import backend.models.core.Company;
import backend.models.core.CompanyMembership;
import backend.models.core.Coupon;
import backend.models.core.KitSlot;
import backend.models.core.KitSlotChoice;
import backend.models.core.Product;
import backend.models.core.ProductBundle;
import backend.models.core.ProductKit;
import backend.models.core.User;
import backend.models.enums.CompanyMembershipStatus;
import backend.models.enums.CompanyRole;
import backend.models.enums.DiscountType;
import backend.models.enums.ProductStatus;
import backend.models.enums.UserTier;
import backend.repositories.BundleRepository;
import backend.repositories.CompanyMembershipRepository;
import backend.repositories.CompanyRepository;
import backend.repositories.CouponRepository;
import backend.repositories.ProductKitRepository;
import backend.repositories.ProductRepository;
import backend.services.intf.payments.PaymentService.PaymentIntentResult;
import backend.services.intf.payments.PaymentService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PricingIT extends AbstractIntegrationIT {

    @Autowired private CompanyRepository companyRepository;
    @Autowired private CompanyMembershipRepository membershipRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private BundleRepository bundleRepository;
    @Autowired private ProductKitRepository kitRepository;
    @Autowired private CouponRepository couponRepository;

    @MockitoBean private PaymentService paymentService;

    // ── Setup helpers ─────────────────────────────────────────────────────────

    private Company createCompany(User owner) {
        Company c = new Company();
        c.setOwner(owner);
        c.setName("Pricing Company " + UUID.randomUUID());
        return companyRepository.save(c);
    }

    private void addMember(User user, Company company, CompanyRole role) {
        CompanyMembership m = new CompanyMembership();
        m.setCompany(company);
        m.setUser(user);
        m.setRole(role);
        m.setStatus(CompanyMembershipStatus.ACTIVE);
        membershipRepository.save(m);
    }

    private Product createActiveListedProduct(Company company, BigDecimal price) {
        Product p = new Product();
        p.setCompany(company);
        p.setName("Pricing Product " + UUID.randomUUID());
        p.setPrice(price);
        p.setStatus(ProductStatus.ACTIVE);
        // listed defaults to true
        return productRepository.save(p);
    }

    private String quoteBody(UUID productId, int qty) throws Exception {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("productId", productId.toString());
        item.put("quantity", qty);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", List.of(item));
        return objectMapper.writeValueAsString(body);
    }

    private static Map<String, Object> line(UUID productId, int quantity) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("productId", productId);
        line.put("quantity", quantity);
        return line;
    }

    private static Map<String, Object> bundleLine(UUID bundleId, int quantity) {
        return Map.of("bundleId", bundleId, "quantity", quantity);
    }

    private UUID createBundle(Company company, Product product, int quantity, String price) {
        ProductBundle bundle = new ProductBundle();
        bundle.setCompany(company);
        bundle.setName("Pricing Bundle");
        bundle.setPrice(new BigDecimal(price));
        bundle.setStatus(ProductStatus.ACTIVE);
        bundle.setListed(true);
        BundleItem item = new BundleItem();
        item.setBundle(bundle);
        item.setProduct(product);
        item.setQuantity(quantity);
        bundle.setItems(new ArrayList<>(List.of(item)));
        return bundleRepository.save(bundle).getId();
    }

    /** A kit with one slot offering {@code product}, and the line that picks it. */
    private Map<String, Object> createKitLine(Company company, Product product, String priceDelta, int slotQuantity) {
        ProductKit kit = new ProductKit();
        kit.setCompany(company);
        kit.setName("Pricing Kit");
        kit.setStatus(ProductStatus.ACTIVE);
        kit.setListed(true);
        KitSlot slot = new KitSlot();
        slot.setKit(kit);
        slot.setName("Slot");
        slot.setMaxQty(slotQuantity);
        KitSlotChoice choice = new KitSlotChoice();
        choice.setSlot(slot);
        choice.setProduct(product);
        choice.setPriceDelta(new BigDecimal(priceDelta));
        slot.setChoices(new ArrayList<>(List.of(choice)));
        kit.setSlots(new ArrayList<>(List.of(slot)));
        UUID kitId = kitRepository.save(kit).getId();
        UUID slotId = jdbcTemplate.queryForObject("select id from kit_slots where kit_id = ?", UUID.class, kitId);
        return Map.of("kitId", kitId, "quantity", 1, "kitSelections", List.of(
                Map.of("slotId", slotId, "productId", product.getId(), "quantity", slotQuantity)));
    }

    private void createCoupon(Company company, String code, String percent, String minOrderAmount) {
        Coupon coupon = new Coupon();
        coupon.setCompany(company);
        coupon.setCode(code);
        coupon.setName(code);
        coupon.setType(DiscountType.PERCENTAGE);
        coupon.setValue(new BigDecimal(percent));
        coupon.setMinOrderAmount(minOrderAmount != null ? new BigDecimal(minOrderAmount) : null);
        couponRepository.save(coupon);
    }

    @SafeVarargs
    private ResultActions quote(User user, Map<String, Object>... items) throws Exception {
        var request = post("/pricing/quote")
                .header("User-Agent", TEST_USER_AGENT)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("items", items, "currency", "USD")));
        if (user != null) request.header("Authorization", bearer(accessTokenFor(user)));
        return mockMvc.perform(request);
    }

    @SafeVarargs
    private ResultActions order(User user, String currency, String coupon, Map<String, Object>... items) throws Exception {
        when(paymentService.createPaymentIntent(anyLong(), anyString(), any(), any())).thenAnswer(inv -> {
            String id = "pi_" + UUID.randomUUID();
            return new PaymentIntentResult(id, id + "_secret", inv.getArgument(0), inv.getArgument(1),
                    "requires_payment_method", null);
        });
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("currency", currency);
        body.put("couponCode", coupon);
        body.put("shipRecipientName", "Grace Hopper");
        body.put("shipStreet", "1 Compiler Lane");
        body.put("shipCity", "Arlington");
        body.put("shipState", "VA");
        body.put("shipPostalCode", "22201");
        body.put("shipCountry", "US");
        return mockMvc.perform(post("/orders")
                .header("Authorization", bearer(accessTokenFor(user)))
                .header("User-Agent", TEST_USER_AGENT)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(withCheckoutTotals(user, body))));
    }

    // ── POST /pricing/quote ───────────────────────────────────────────────────

    @Test
    void quote_returnsSubtotalForActiveProduct() throws Exception {
        User owner = createActiveUser("pricing-quote-owner@example.com", "Password1!");
        Company company = createCompany(owner);
        addMember(owner, company, CompanyRole.OWNER);
        Product product = createActiveListedProduct(company, BigDecimal.valueOf(15.00));

        mockMvc.perform(post("/pricing/quote")
                        .header("Authorization", bearer(accessTokenFor(owner)))
                        .header("User-Agent", TEST_USER_AGENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(quoteBody(product.getId(), 2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.subtotal").value(30.00))
                .andExpect(jsonPath("$.data.finalTotal").value(30.00))
                .andExpect(jsonPath("$.data.currency").value("USD"))
                .andExpect(jsonPath("$.data.lines", hasSize(1)));
    }

    @Test
    void quote_allowsAnonymousCallerWithoutAuth() throws Exception {
        User owner = createActiveUser("pricing-anon-owner@example.com", "Password1!");
        Company company = createCompany(owner);
        Product product = createActiveListedProduct(company, BigDecimal.valueOf(10.00));

        mockMvc.perform(post("/pricing/quote")
                        .header("User-Agent", TEST_USER_AGENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(quoteBody(product.getId(), 1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.subtotal").value(10.00))
                .andExpect(jsonPath("$.data.finalTotal").value(10.00));
    }

    /** One stale line must not stop the rest of the cart from being priced. */
    @Test
    void quote_reportsLinesThatCannotBeBoughtAndPricesTheRest() throws Exception {
        Company company = createCompany(createActiveUser("pricing-draft-owner@example.com", "Password1!"));
        Product draft = createActiveListedProduct(company, BigDecimal.valueOf(99.00));
        draft.setStatus(ProductStatus.DRAFT);
        productRepository.save(draft);
        Product good = createActiveListedProduct(company, BigDecimal.valueOf(10.00));

        quote(null, line(UUID.randomUUID(), 1), line(draft.getId(), 1), line(good.getId(), 2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.availability[0].reason").value("NOT_PURCHASABLE"))
                .andExpect(jsonPath("$.data.availability[1].reason").value("NOT_PURCHASABLE"))
                .andExpect(jsonPath("$.data.availability[1].unitPrice").value(nullValue()))
                .andExpect(jsonPath("$.data.availability[2].available").value(true))
                .andExpect(jsonPath("$.data.lines", hasSize(1)))
                .andExpect(jsonPath("$.data.lines[0].index").value(2))
                .andExpect(jsonPath("$.data.finalTotal").value(20.00));
    }

    @Test
    void quote_flagsALineWhosePriceChanged() throws Exception {
        Company company = createCompany(createActiveUser("pricing-changed-owner@example.com", "Password1!"));
        Product product = createActiveListedProduct(company, BigDecimal.valueOf(12.00));
        Map<String, Object> stale = line(product.getId(), 1);
        stale.put("expectedUnitPrice", 10.00);
        Map<String, Object> current = line(product.getId(), 1);
        current.put("expectedUnitPrice", 12);

        quote(null, stale, current)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.availability[0].priceChanged").value(true))
                .andExpect(jsonPath("$.data.availability[0].unitPrice").value(12.00))
                .andExpect(jsonPath("$.data.availability[1].priceChanged").value(false));
    }

    /** 3 units on hand: one bundle of two fits, and so does one loose unit, but not two bundles. */
    @Test
    void quote_checksBundleComponentsTogetherWithTheRestOfTheCart() throws Exception {
        Company company = createCompany(createActiveUser("pricing-bundle-owner@example.com", "Password1!"));
        Product product = createActiveListedProduct(company, BigDecimal.valueOf(10.00));
        product.setStock(3);
        product = productRepository.save(product);
        UUID bundleId = createBundle(company, product, 2, "15.00");

        quote(null, bundleLine(bundleId, 1), line(product.getId(), 1))
                .andExpect(jsonPath("$.data.availability[0].available").value(true))
                .andExpect(jsonPath("$.data.availability[1].available").value(true));
        quote(null, bundleLine(bundleId, 2))
                .andExpect(jsonPath("$.data.availability[0].reason").value("INSUFFICIENT_STOCK"))
                .andExpect(jsonPath("$.data.availability[0].availableQuantity").value(1));
        quote(null, bundleLine(bundleId, 1), line(product.getId(), 2))
                .andExpect(jsonPath("$.data.availability[0].available").value(false))
                .andExpect(jsonPath("$.data.availability[1].available").value(true));
    }

    @Test
    void quote_pricesAKitTheWayTheOrderDoes() throws Exception {
        User buyer = createActiveUser("pricing-kit-buyer@example.com", "Password1!");
        Company company = createCompany(createActiveUser("pricing-kit-owner@example.com", "Password1!"));
        Product product = createActiveListedProduct(company, BigDecimal.valueOf(10.00));
        Map<String, Object> kit = createKitLine(company, product, "2.50", 2);

        quote(buyer, kit)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.availability[0].unitPrice").value(25.00))
                .andExpect(jsonPath("$.data.finalTotal").value(25.00));
        order(buyer, "USD", null, kit)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.totalAmount").value(25.00));
    }

    @Test
    void premiumMemberPaysFivePercentLess() throws Exception {
        User member = createActiveUser("pricing-premium@example.com", "Password1!");
        member.setTier(UserTier.PREMIUM);
        userRepository.save(member);
        Company company = createCompany(createActiveUser("pricing-premium-owner@example.com", "Password1!"));
        Product product = createActiveListedProduct(company, BigDecimal.valueOf(100.00));

        quote(member, line(product.getId(), 1))
                .andExpect(jsonPath("$.data.premiumDiscount").value(5.00))
                .andExpect(jsonPath("$.data.finalTotal").value(95.00));
        order(member, "USD", null, line(product.getId(), 1))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.totalAmount").value(95.00));
    }

    @Test
    void couponDiscountsOnlyItsOwnSellersItems() throws Exception {
        User buyer = createActiveUser("pricing-coupon-buyer@example.com", "Password1!");
        Company mine = createCompany(createActiveUser("pricing-coupon-owner@example.com", "Password1!"));
        Company other = createCompany(createActiveUser("pricing-coupon-other@example.com", "Password1!"));
        Product a = createActiveListedProduct(mine, BigDecimal.valueOf(40.00));
        Product b = createActiveListedProduct(other, BigDecimal.valueOf(60.00));
        createCoupon(mine, "HALFOFF", "50", null);

        order(buyer, "USD", "HALFOFF", line(a.getId(), 1), line(b.getId(), 1))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.totalAmount").value(80.00));
        order(buyer, "USD", "HALFOFF", line(b.getId(), 1))
                .andExpect(status().isBadRequest());
    }

    /** "Spend 50" means 50 with the seller who offers the coupon. */
    @Test
    void couponMinimumCountsOnlyItsOwnSellersItems() throws Exception {
        User buyer = createActiveUser("pricing-min-buyer@example.com", "Password1!");
        Company mine = createCompany(createActiveUser("pricing-min-owner@example.com", "Password1!"));
        Company other = createCompany(createActiveUser("pricing-min-other@example.com", "Password1!"));
        Product a = createActiveListedProduct(mine, BigDecimal.valueOf(40.00));
        Product b = createActiveListedProduct(other, BigDecimal.valueOf(60.00));
        createCoupon(mine, "SPEND50", "50", "50.00");

        order(buyer, "USD", "SPEND50", line(a.getId(), 1), line(b.getId(), 1)).andExpect(status().isBadRequest());
        order(buyer, "USD", "SPEND50", line(a.getId(), 2), line(b.getId(), 1))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.totalAmount").value(100.00));
    }

    @Test
    void marketplaceCouponCoversEverythingListedThere() throws Exception {
        User buyer = createActiveUser("pricing-mkt-buyer@example.com", "Password1!");
        Company marketplace = createCompany(createActiveUser("pricing-mkt-owner@example.com", "Password1!"));
        Company vendor = createCompany(createActiveUser("pricing-mkt-vendor@example.com", "Password1!"));
        Product listed = createActiveListedProduct(vendor, BigDecimal.valueOf(40.00));
        listed.setMarketplaceId(marketplace.getId());
        listed = productRepository.save(listed);
        Product elsewhere = createActiveListedProduct(vendor, BigDecimal.valueOf(60.00));
        createCoupon(marketplace, "MARKET50", "50", null);

        order(buyer, "USD", "MARKET50", line(listed.getId(), 1), line(elsewhere.getId(), 1))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.totalAmount").value(80.00));
    }

    /** 100 JPY is worth less than 1 USD, so the buyer must not pick the currency of the number. */
    @Test
    void orderCurrencyMustMatchTheItems() throws Exception {
        User buyer = createActiveUser("pricing-fx-buyer@example.com", "Password1!");
        Company company = createCompany(createActiveUser("pricing-fx-owner@example.com", "Password1!"));
        Product usd = createActiveListedProduct(company, BigDecimal.valueOf(100.00));
        Product eur = createActiveListedProduct(company, BigDecimal.valueOf(50.00));
        eur.setCurrency("EUR");
        eur = productRepository.save(eur);
        Product jpy = createActiveListedProduct(company, BigDecimal.valueOf(500.00));
        jpy.setCurrency("JPY");
        jpy = productRepository.save(jpy);

        order(buyer, "JPY", null, line(usd.getId(), 1)).andExpect(status().isBadRequest());
        order(buyer, "USD", null, line(usd.getId(), 1), line(eur.getId(), 1)).andExpect(status().isBadRequest());
        // Amounts are sent to Stripe in hundredths, which would charge 100 times too much here.
        order(buyer, "JPY", null, line(jpy.getId(), 1)).andExpect(status().isBadRequest());
        order(buyer, "EUR", null, line(eur.getId(), 1)).andExpect(status().isCreated());

        quote(null, line(usd.getId(), 1), line(eur.getId(), 1))
                .andExpect(jsonPath("$.data.availability[1].reason").value("CURRENCY_MISMATCH"))
                .andExpect(jsonPath("$.data.finalTotal").value(100.00));
    }

    @Test
    void quote_returns400WhenItemsEmpty() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", List.of());

        mockMvc.perform(post("/pricing/quote")
                        .header("User-Agent", TEST_USER_AGENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void quote_returns400WhenBothProductIdAndBundleIdSet() throws Exception {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("productId", UUID.randomUUID().toString());
        item.put("bundleId", UUID.randomUUID().toString());
        item.put("quantity", 1);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", List.of(item));

        mockMvc.perform(post("/pricing/quote")
                        .header("User-Agent", TEST_USER_AGENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void quote_returns400WhenNeitherProductIdNorBundleIdSet() throws Exception {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("quantity", 1);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", List.of(item));

        mockMvc.perform(post("/pricing/quote")
                        .header("User-Agent", TEST_USER_AGENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void quote_multipleItemsComputeCorrectSubtotal() throws Exception {
        User owner = createActiveUser("pricing-multi-owner@example.com", "Password1!");
        Company company = createCompany(owner);
        Product p1 = createActiveListedProduct(company, BigDecimal.valueOf(5.00));
        Product p2 = createActiveListedProduct(company, BigDecimal.valueOf(10.00));

        Map<String, Object> item1 = new LinkedHashMap<>();
        item1.put("productId", p1.getId().toString());
        item1.put("quantity", 2); // 10.00

        Map<String, Object> item2 = new LinkedHashMap<>();
        item2.put("productId", p2.getId().toString());
        item2.put("quantity", 3); // 30.00

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", List.of(item1, item2));

        mockMvc.perform(post("/pricing/quote")
                        .header("User-Agent", TEST_USER_AGENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.subtotal").value(40.00))
                .andExpect(jsonPath("$.data.lines", hasSize(2)));
    }
}
