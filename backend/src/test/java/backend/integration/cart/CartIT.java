package backend.integration.cart;

import backend.exceptions.http.InternalServerErrorException;
import backend.integration.AbstractIntegrationIT;
import backend.models.core.Company;
import backend.models.core.KitSlot;
import backend.models.core.KitSlotChoice;
import backend.models.core.Product;
import backend.models.core.ProductKit;
import backend.models.core.User;
import backend.models.enums.ProductStatus;
import backend.repositories.CompanyRepository;
import backend.repositories.ProductKitRepository;
import backend.repositories.ProductRepository;
import backend.services.intf.payments.PaymentService;
import backend.services.intf.payments.PaymentService.PaymentIntentResult;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.math.BigDecimal;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** #97 — the signed-in buyer's cart on the server. */
class CartIT extends AbstractIntegrationIT {

    @MockitoBean private PaymentService paymentService;

    @Autowired private CompanyRepository companyRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductKitRepository kitRepository;

    private User buyer;
    private Company company;
    private Product lamp;
    private Product desk;

    @BeforeEach
    void setUp() {
        when(paymentService.createPaymentIntent(anyLong(), anyString(), any(), any())).thenAnswer(inv -> {
            String id = "pi_" + UUID.randomUUID();
            return new PaymentIntentResult(id, id + "_secret", inv.getArgument(0), inv.getArgument(1),
                    "requires_payment_method", null);
        });
        buyer = createActiveUser("cart-buyer@example.com", "Password1!");
        company = new Company();
        company.setOwner(createActiveUser("cart-merchant@example.com", "Password1!"));
        company.setName("Cart Co");
        company = companyRepository.save(company);
        lamp = product("Lamp", "20.00");
        desk = product("Desk", "90.00");
    }

    @Test
    void shouldSetTheQuantityOfALineInsteadOfAddingToIt() throws Exception {
        put(line(lamp, 2));
        JsonNode cart = put(line(lamp, 3));

        assertEquals(1, cart.get("items").size());
        JsonNode item = cart.get("items").get(0);
        assertEquals(3, item.get("quantity").asInt());
        assertEquals("Lamp", item.get("name").asText());
        assertEquals(20.0, item.get("unitPrice").asDouble());
        assertEquals("USD", item.get("currency").asText());
        assertEquals(cart, call(buyer, get("/cart"), null, 200));
    }

    /** The buyer must keep seeing that the price changed until they accept it. */
    @Test
    void shouldKeepTheAcceptedPriceUntilANewOneIsSent() throws Exception {
        put(line(lamp, 1));
        jdbcTemplate.update("update products set price = 25 where id = ?", lamp.getId());

        assertEquals(20.0, put(line(lamp, 2)).get("items").get(0).get("unitPrice").asDouble());

        Map<String, Object> accepted = line(lamp, 2);
        accepted.put("unitPrice", 25);
        assertEquals(25.0, put(accepted).get("items").get(0).get("unitPrice").asDouble());
    }

    @Test
    void shouldRejectItemsThatCannotBeBought() throws Exception {
        lamp.setStatus(ProductStatus.DRAFT);
        productRepository.save(lamp);

        call(buyer, MockMvcRequestBuilders.put("/cart/items"),
                line(lamp, 1), 404);
        call(buyer, MockMvcRequestBuilders.put("/cart/items"),
                line(desk, 1000), 400);
        call(buyer, MockMvcRequestBuilders.put("/cart/items"),
                Map.of("quantity", 1), 400);
        assertEquals(0, call(buyer, get("/cart"), null, 200).get("items").size());
    }

    /** It stays visible, so the quote can tell the buyer about it. */
    @Test
    void shouldKeepALineWhoseProductWasWithdrawn() throws Exception {
        put(line(lamp, 1));
        lamp.setStatus(ProductStatus.DRAFT);
        productRepository.save(lamp);

        JsonNode cart = call(buyer, get("/cart"), null, 200);
        assertEquals("Lamp", cart.get("items").get(0).get("name").asText());
    }

    @Test
    void shouldTreatTheSameKitConfigurationAsOneLine() throws Exception {
        ProductKit kit = kit();
        List<UUID> slots = jdbcTemplate.queryForList(
                "select id from kit_slots where kit_id = ? order by name", UUID.class, kit.getId());
        Map<String, Object> first = Map.of("slotId", slots.get(0), "productId", lamp.getId(), "quantity", 1);
        Map<String, Object> second = Map.of("slotId", slots.get(1), "productId", desk.getId(), "quantity", 1);

        put(Map.of("kitId", kit.getId(), "quantity", 1, "kitSelections", List.of(first, second)));
        JsonNode cart = put(Map.of("kitId", kit.getId(), "quantity", 2, "kitSelections", List.of(second, first)));

        assertEquals(1, cart.get("items").size());
        JsonNode item = cart.get("items").get(0);
        assertEquals(2, item.get("quantity").asInt());
        assertEquals(110.0, item.get("unitPrice").asDouble());
        assertEquals(2, item.get("kitSelections").size());
        assertTrue(item.get("detail").asText().contains("A: Lamp"));

        call(buyer, MockMvcRequestBuilders.put("/cart/items"),
                Map.of("kitId", kit.getId(), "quantity", 1, "kitSelections", List.of(first)), 400);

        Map<String, Object> order = Map.of("kitId", kit.getId(), "quantity", 2,
                "kitSelections", List.of(second, first));
        assertEquals(201, submitOrder(null, order).getStatus());
        assertEquals(0, call(buyer, get("/cart"), null, 200).get("items").size());
    }

    @Test
    void mergeShouldKeepTheLargerQuantityAndBeRepeatable() throws Exception {
        put(line(lamp, 5));
        Product withdrawn = product("Withdrawn", "1.00");
        withdrawn.setStatus(ProductStatus.DRAFT);
        productRepository.save(withdrawn);
        Map<String, Object> guestCart = Map.of("items", List.of(line(lamp, 2), line(desk, 1), line(withdrawn, 1)));

        JsonNode first = call(buyer, post("/cart/merge"), guestCart, 200);
        JsonNode second = call(buyer, post("/cart/merge"), guestCart, 200);

        assertEquals(1, first.get("skippedItems").asInt());
        assertEquals(first, second);
        assertEquals(2, second.get("items").size());
        assertEquals(5, second.get("items").get(0).get("quantity").asInt());
        assertEquals(1, second.get("items").get(1).get("quantity").asInt());
    }

    @Test
    void shouldLimitTheNumberOfLines() throws Exception {
        put(line(lamp, 1));
        jdbcTemplate.update("""
                insert into cart_items (id, user_id, line_key, product_id, quantity, unit_price, currency,
                                        company_id, name, added_at)
                select gen_random_uuid(), ?, 'filler-' || n, gen_random_uuid(), 1, 1, 'USD', ?, 'Filler', now()
                from generate_series(1, 99) n
                """, buyer.getId(), company.getId());

        call(buyer, MockMvcRequestBuilders.put("/cart/items"),
                line(desk, 1), 400);
        assertEquals(1, call(buyer, post("/cart/merge"), Map.of("items", List.of(line(desk, 1))), 200)
                .get("skippedItems").asInt());
        assertEquals(100, put(line(lamp, 2)).get("items").size());
    }

    @Test
    void shouldOnlyTouchTheCallersOwnCart() throws Exception {
        User other = createActiveUser("cart-other@example.com", "Password1!");
        String itemId = put(line(lamp, 1)).get("items").get(0).get("id").asText();

        assertEquals(0, call(other, get("/cart"), null, 200).get("items").size());
        call(other, delete("/cart/items/" + itemId), null, 200);
        call(other, delete("/cart"), null, 200);
        assertEquals(1, call(buyer, get("/cart"), null, 200).get("items").size());
        assertEquals(401, mockMvc.perform(get("/cart").header("User-Agent", TEST_USER_AGENT))
                .andReturn().getResponse().getStatus());

        assertEquals(0, call(buyer, delete("/cart/items/" + itemId), null, 200).get("items").size());
        put(line(desk, 1));
        assertEquals(0, call(buyer, delete("/cart"), null, 200).get("items").size());
    }

    @Test
    void shouldKeepOneLineWhenTheSameItemIsAddedConcurrently() throws Exception {
        int requests = 6;
        ExecutorService pool = Executors.newFixedThreadPool(requests);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<JsonNode>> results = new ArrayList<>();
            for (int i = 0; i < requests; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return put(line(lamp, 2));
                }));
            }
            start.countDown();
            for (Future<JsonNode> result : results) {
                assertEquals(1, result.get(30, TimeUnit.SECONDS).get("items").size());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ── Orders ────────────────────────────────────────────────────────────────

    @Test
    void placingAnOrderShouldRemoveOnlyTheOrderedLines() throws Exception {
        put(line(lamp, 1));
        put(line(desk, 1));

        assertEquals(201, submitOrder("key-1", line(lamp, 1)).getStatus());
        JsonNode cart = call(buyer, get("/cart"), null, 200);
        assertEquals(1, cart.get("items").size());
        assertEquals("Desk", cart.get("items").get(0).get("name").asText());

        // Repeating the request returns the same order and must not empty the cart again.
        put(line(lamp, 4));
        assertEquals(200, submitOrder("key-1", line(lamp, 1)).getStatus());
        assertEquals(2, call(buyer, get("/cart"), null, 200).get("items").size());
    }

    @Test
    void shouldKeepTheCartWhenTheOrderCouldNotBePlaced() throws Exception {
        put(line(lamp, 1));
        doThrow(new InternalServerErrorException())
                .when(paymentService).createPaymentIntent(anyLong(), anyString(), any(), any());

        assertEquals(500, submitOrder(null, line(lamp, 1)).getStatus());
        assertEquals(1, call(buyer, get("/cart"), null, 200).get("items").size());
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private Product product(String name, String price) {
        Product product = new Product();
        product.setCompany(company);
        product.setName(name);
        product.setPrice(new BigDecimal(price));
        product.setStock(50);
        product.setStatus(ProductStatus.ACTIVE);
        product.setPurchasable(true);
        product.setListed(true);
        return productRepository.save(product);
    }

    /** Slot A offers the lamp and slot B the desk; both are required. */
    private ProductKit kit() {
        ProductKit kit = new ProductKit();
        kit.setCompany(company);
        kit.setName("Cart Kit");
        kit.setStatus(ProductStatus.ACTIVE);
        kit.setListed(true);
        kit.setSlots(new ArrayList<>(List.of(slot(kit, "A", lamp), slot(kit, "B", desk))));
        return kitRepository.save(kit);
    }

    private static KitSlot slot(ProductKit kit, String name, Product product) {
        KitSlot slot = new KitSlot();
        slot.setKit(kit);
        slot.setName(name);
        slot.setRequired(true);
        KitSlotChoice choice = new KitSlotChoice();
        choice.setSlot(slot);
        choice.setProduct(product);
        slot.setChoices(new ArrayList<>(List.of(choice)));
        return slot;
    }

    private static Map<String, Object> line(Product product, int quantity) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("productId", product.getId());
        line.put("quantity", quantity);
        return line;
    }

    private JsonNode put(Map<String, Object> line) throws Exception {
        return call(buyer, MockMvcRequestBuilders.put("/cart/items"),
                line, 200);
    }

    private JsonNode call(User user, MockHttpServletRequestBuilder request, Object body, int status) throws Exception {
        request.header("Authorization", bearer(accessTokenFor(user))).header("User-Agent", TEST_USER_AGENT);
        if (body != null) {
            request.contentType("application/json").content(objectMapper.writeValueAsString(body));
        }
        MockHttpServletResponse response = mockMvc.perform(request).andReturn().getResponse();
        assertEquals(status, response.getStatus(), response.getContentAsString());
        return objectMapper.readTree(response.getContentAsString()).get("data");
    }

    private MockHttpServletResponse submitOrder(String key, Map<String, Object> item) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", List.of(item));
        body.put("currency", "USD");
        body.put("shipRecipientName", "Grace Hopper");
        body.put("shipStreet", "1 Compiler Lane");
        body.put("shipCity", "Arlington");
        body.put("shipState", "VA");
        body.put("shipPostalCode", "22201");
        body.put("shipCountry", "US");
        MockHttpServletRequestBuilder request = post("/orders")
                .header("Authorization", bearer(accessTokenFor(buyer)))
                .header("User-Agent", TEST_USER_AGENT)
                .contentType("application/json")
                .content(objectMapper.writeValueAsString(withCheckoutTotals(buyer, body)));
        if (key != null) request.header("Idempotency-Key", key);
        return mockMvc.perform(request).andReturn().getResponse();
    }
}
