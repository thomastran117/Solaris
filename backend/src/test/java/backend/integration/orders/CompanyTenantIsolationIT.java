package backend.integration.orders;

import backend.integration.AbstractIntegrationIT;
import backend.models.core.Company;
import backend.models.core.CompanyMembership;
import backend.models.core.Order;
import backend.models.core.OrderItem;
import backend.models.core.Product;
import backend.models.core.User;
import backend.models.enums.CompanyMembershipStatus;
import backend.models.enums.CompanyRole;
import backend.models.enums.CompanyStatus;
import backend.models.enums.FulfillmentStatus;
import backend.models.enums.OrderStatus;
import backend.models.enums.ProductStatus;
import backend.repositories.CompanyMembershipRepository;
import backend.repositories.CompanyRepository;
import backend.repositories.OrderRepository;
import backend.repositories.ProductRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Cross-tenant regression tests (#92). Unlike the "stranger" cases elsewhere, the caller
 * here is a legitimate member of company A who passes company B's ids through A's own
 * path, or acts on an order A shares with B. The backend must answer as if the id did not
 * exist (404) or reject the input (400), and must change nothing.
 */
class CompanyTenantIsolationIT extends AbstractIntegrationIT {

    @Autowired private CompanyRepository companyRepository;
    @Autowired private CompanyMembershipRepository membershipRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private OrderRepository orderRepository;

    /** Two companies, each with an owner, plus a customer. */
    private record Tenants(User ownerA, Company a, User ownerB, Company b, User customer) {}

    private Tenants tenants(String tag) {
        User ownerA = createActiveUser(tag + "-owner-a@example.com", "Password1!");
        User ownerB = createActiveUser(tag + "-owner-b@example.com", "Password1!");
        User customer = createActiveUser(tag + "-customer@example.com", "Password1!");
        Company a = createCompany(ownerA);
        Company b = createCompany(ownerB);
        addMember(ownerA, a, CompanyRole.OWNER);
        addMember(ownerB, b, CompanyRole.OWNER);
        return new Tenants(ownerA, a, ownerB, b, customer);
    }

    private Company createCompany(User owner) {
        Company c = new Company();
        c.setOwner(owner);
        c.setName("Tenant " + UUID.randomUUID());
        c.setStatus(CompanyStatus.ACTIVE);
        return companyRepository.save(c);
    }

    private CompanyMembership addMember(User user, Company company, CompanyRole role) {
        CompanyMembership m = new CompanyMembership();
        m.setCompany(company);
        m.setUser(user);
        m.setRole(role);
        m.setStatus(CompanyMembershipStatus.ACTIVE);
        return membershipRepository.save(m);
    }

    private Product createProduct(Company company) {
        Product p = new Product();
        p.setCompany(company);
        p.setName("Product of " + company.getName());
        p.setPrice(BigDecimal.TEN);
        p.setStatus(ProductStatus.ACTIVE);
        return productRepository.save(p);
    }

    private Order createOrder(User customer, OrderStatus status, FulfillmentStatus itemStatus, Product... products) {
        Order order = new Order();
        order.setUser(customer);
        order.setTotalAmount(BigDecimal.valueOf(9.99 * products.length));
        order.setStatus(status);
        for (Product product : products) {
            OrderItem item = new OrderItem();
            item.setOrder(order);
            item.setProduct(product);
            item.setQuantity(1);
            item.setUnitPrice(BigDecimal.valueOf(9.99));
            item.setDiscountAmount(BigDecimal.ZERO);
            item.setPromotionSavings(BigDecimal.ZERO);
            item.setProductName(product.getName());
            item.setFulfillmentStatus(itemStatus);
            order.getItems().add(item);
        }
        return orderRepository.save(order);
    }

    private MockHttpServletRequestBuilder as(User user, MockHttpServletRequestBuilder request) {
        return request.header("Authorization", bearer(accessTokenFor(user)))
                .header("User-Agent", TEST_USER_AGENT);
    }

    private static final String SHIP_BODY = "{\"trackingNumber\":\"TRK-EVIL\",\"carrier\":\"UPS\"}";

    // ── Another company's order through your own company path ─────────────────

    @Test
    void memberOfA_cannotReadOrAdvanceBsOrder_throughAsPath() throws Exception {
        Tenants t = tenants("cross-order");
        Order bOrder = createOrder(t.customer(), OrderStatus.PAID, FulfillmentStatus.PENDING, createProduct(t.b()));
        String base = "/companies/" + t.a().getId() + "/orders/" + bOrder.getId();

        mockMvc.perform(as(t.ownerA(), get(base))).andExpect(status().isNotFound());
        mockMvc.perform(as(t.ownerA(), post(base + "/pack"))).andExpect(status().isNotFound());
        mockMvc.perform(as(t.ownerA(), post(base + "/cancel"))).andExpect(status().isNotFound());
        mockMvc.perform(as(t.ownerA(), get(base + "/risk"))).andExpect(status().isNotFound());

        assertEquals(OrderStatus.PAID, orderRepository.findById(bOrder.getId()).orElseThrow().getStatus());
    }

    @Test
    void memberOfA_cannotUseBsCompanyPath() throws Exception {
        Tenants t = tenants("foreign-path");
        Order bOrder = createOrder(t.customer(), OrderStatus.PAID, FulfillmentStatus.PENDING, createProduct(t.b()));

        mockMvc.perform(as(t.ownerA(), get("/companies/" + t.b().getId() + "/orders")))
                .andExpect(status().isForbidden());
        mockMvc.perform(as(t.ownerA(), post("/companies/" + t.b().getId() + "/orders/" + bOrder.getId() + "/pack")))
                .andExpect(status().isForbidden());
    }

    // ── Mixed-vendor orders ───────────────────────────────────────────────────

    @Test
    void oneVendorOfAMixedOrder_cannotPackShipOrDeliverIt() throws Exception {
        Tenants t = tenants("mixed");
        Order packed = createOrder(t.customer(), OrderStatus.PACKED, FulfillmentStatus.PACKED,
                createProduct(t.a()), createProduct(t.b()));
        String base = "/companies/" + t.a().getId() + "/orders/" + packed.getId();

        mockMvc.perform(as(t.ownerA(), post(base + "/ship")
                        .contentType(MediaType.APPLICATION_JSON).content(SHIP_BODY)))
                .andExpect(status().isNotFound());
        mockMvc.perform(as(t.ownerA(), post(base + "/deliver"))).andExpect(status().isNotFound());

        Order after = orderRepository.findById(packed.getId()).orElseThrow();
        assertEquals(OrderStatus.PACKED, after.getStatus());
        assertNull(after.getTrackingNumber(), "the other vendor's tracking must not be overwritten");

        Order paid = createOrder(t.customer(), OrderStatus.PAID, FulfillmentStatus.PENDING,
                createProduct(t.a()), createProduct(t.b()));
        mockMvc.perform(as(t.ownerA(), post("/companies/" + t.a().getId() + "/orders/" + paid.getId() + "/pack")))
                .andExpect(status().isNotFound());
        assertEquals(OrderStatus.PAID, orderRepository.findById(paid.getId()).orElseThrow().getStatus());
    }

    @Test
    void exclusiveOrder_canStillBeFulfilled() throws Exception {
        Tenants t = tenants("exclusive");
        Order order = createOrder(t.customer(), OrderStatus.PAID, FulfillmentStatus.PENDING, createProduct(t.a()));

        mockMvc.perform(as(t.ownerA(), post("/companies/" + t.a().getId() + "/orders/" + order.getId() + "/pack")))
                .andExpect(status().isOk());
        assertEquals(OrderStatus.PACKED, orderRepository.findById(order.getId()).orElseThrow().getStatus());
    }

    @Test
    void ship_withItemIdsFromAnotherOrder_isRejected() throws Exception {
        Tenants t = tenants("ship-items");
        Order mine = createOrder(t.customer(), OrderStatus.PACKED, FulfillmentStatus.PACKED, createProduct(t.a()));
        Order other = createOrder(t.customer(), OrderStatus.PACKED, FulfillmentStatus.PACKED, createProduct(t.a()));
        UUID foreignItem = other.getItems().get(0).getId();

        mockMvc.perform(as(t.ownerA(), post("/companies/" + t.a().getId() + "/orders/" + mine.getId() + "/ship")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of(
                                "trackingNumber", "TRK-1", "itemIds", List.of(foreignItem))))))
                .andExpect(status().isBadRequest());
    }

    // ── Driver assignment ─────────────────────────────────────────────────────

    @Test
    void assignDriver_requiresAnActiveMemberOfTheCompany() throws Exception {
        Tenants t = tenants("driver");
        Order order = createOrder(t.customer(), OrderStatus.PACKED, FulfillmentStatus.PACKED, createProduct(t.a()));
        String url = "/companies/" + t.a().getId() + "/orders/" + order.getId() + "/assign-driver";
        User staffOfB = createActiveUser("driver-b-staff@example.com", "Password1!");
        addMember(staffOfB, t.b(), CompanyRole.EMPLOYEE);
        User driver = createActiveUser("driver-a-staff@example.com", "Password1!");
        addMember(driver, t.a(), CompanyRole.EMPLOYEE);

        for (UUID notEligible : List.of(t.customer().getId(), staffOfB.getId(), UUID.randomUUID())) {
            mockMvc.perform(as(t.ownerA(), post(url).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"driverUserId\":\"" + notEligible + "\"}")))
                    .andExpect(status().isBadRequest());
        }
        assertNull(orderRepository.findById(order.getId()).orElseThrow().getAssignedDriverId());

        mockMvc.perform(as(t.ownerA(), post(url).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"driverUserId\":\"" + driver.getId() + "\"}")))
                .andExpect(status().isOk());
        assertEquals(driver.getId(), orderRepository.findById(order.getId()).orElseThrow().getAssignedDriverId());
    }

    @Test
    void assignDriver_onAMixedOrder_isNotFound() throws Exception {
        Tenants t = tenants("driver-mixed");
        Order mixed = createOrder(t.customer(), OrderStatus.PACKED, FulfillmentStatus.PACKED,
                createProduct(t.a()), createProduct(t.b()));
        User driver = createActiveUser("driver-mixed-staff@example.com", "Password1!");
        addMember(driver, t.a(), CompanyRole.EMPLOYEE);

        mockMvc.perform(as(t.ownerA(), post("/companies/" + t.a().getId() + "/orders/" + mixed.getId() + "/assign-driver")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"driverUserId\":\"" + driver.getId() + "\"}")))
                .andExpect(status().isNotFound());
        assertNull(orderRepository.findById(mixed.getId()).orElseThrow().getAssignedDriverId());
    }

    // ── Team memberships ──────────────────────────────────────────────────────

    @Test
    void ownerOfA_cannotChangeOrRevokeAMembershipOfB_throughAsPath() throws Exception {
        Tenants t = tenants("team");
        User staffOfB = createActiveUser("team-b-staff@example.com", "Password1!");
        CompanyMembership bMembership = addMember(staffOfB, t.b(), CompanyRole.EMPLOYEE);
        String url = "/companies/" + t.a().getId() + "/team/" + bMembership.getId();

        mockMvc.perform(as(t.ownerA(), patch(url).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"MANAGER\"}")))
                .andExpect(status().isNotFound());
        mockMvc.perform(as(t.ownerA(), delete(url))).andExpect(status().isNotFound());

        CompanyMembership after = membershipRepository.findById(bMembership.getId()).orElseThrow();
        assertEquals(CompanyRole.EMPLOYEE, after.getRole());
        assertEquals(CompanyMembershipStatus.ACTIVE, after.getStatus());
    }

    @Test
    void ownerOfA_canStillManageTheirOwnTeam() throws Exception {
        Tenants t = tenants("team-own");
        User staff = createActiveUser("team-own-staff@example.com", "Password1!");
        CompanyMembership membership = addMember(staff, t.a(), CompanyRole.EMPLOYEE);

        mockMvc.perform(as(t.ownerA(), patch("/companies/" + t.a().getId() + "/team/" + membership.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"MANAGER\"}")))
                .andExpect(status().isOk());
        assertEquals(CompanyRole.MANAGER, membershipRepository.findById(membership.getId()).orElseThrow().getRole());
    }
}
