package backend.integration.search;

import backend.integration.AbstractIntegrationIT;
import backend.models.core.Company;
import backend.models.core.MarketplaceProfile;
import backend.models.core.Product;
import backend.models.core.User;
import backend.models.enums.CompanyStatus;
import backend.models.enums.ProductStatus;
import backend.repositories.CompanyRepository;
import backend.repositories.MarketplaceProfileRepository;
import backend.repositories.ProductRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.elasticsearch.core.query.Query;

import java.math.BigDecimal;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * #96 — bounded, explicit behaviour while Elasticsearch is down (the client is a mock here, made
 * to throw on every search):
 * <ul>
 *   <li>marketplace search answers 503 immediately — it has no database fallback;</li>
 *   <li>company search with a query or filter answers 503;</li>
 *   <li>an unfiltered company listing falls back to PostgreSQL and serves only ACTIVE + listed
 *       products — never drafts or hidden ones.</li>
 * </ul>
 */
class CatalogSearchOutageIT extends AbstractIntegrationIT {

    @Autowired private CompanyRepository companyRepository;
    @Autowired private MarketplaceProfileRepository marketplaceProfileRepository;
    @Autowired private ProductRepository productRepository;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void elasticsearchIsDown() {
        when(elasticsearchOperations.search(any(Query.class), (Class<Object>) any()))
                .thenThrow(new RuntimeException("Connection refused"));
    }

    @Test
    void marketplaceSearch_returns503() throws Exception {
        User owner = createActiveUser("outage-mkt@example.com", "Password1!");
        Company marketplace = company(owner);
        MarketplaceProfile profile = new MarketplaceProfile();
        profile.setCompany(marketplace);
        profile.setSlug("outage-" + UUID.randomUUID().toString().substring(0, 8));
        marketplaceProfileRepository.save(profile);

        mockMvc.perform(get("/marketplaces/{id}/catalog/products", marketplace.getId()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void companySearch_withQuery_returns503() throws Exception {
        Company company = company(createActiveUser("outage-co-q@example.com", "Password1!"));

        mockMvc.perform(get("/companies/{id}/catalog/search", company.getId()).param("q", "lamp"))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void companyListing_withoutFilters_fallsBackToPostgres_activeAndListedOnly() throws Exception {
        Company company = company(createActiveUser("outage-co@example.com", "Password1!"));
        Product visible = product(company, "Visible Lamp", ProductStatus.ACTIVE, true);
        product(company, "Hidden Lamp", ProductStatus.ACTIVE, false);
        product(company, "Draft Lamp", ProductStatus.DRAFT, true);

        mockMvc.perform(get("/companies/{id}/catalog/search", company.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(visible.getId().toString()));
    }

    private Company company(User owner) {
        Company c = new Company();
        c.setOwner(owner);
        c.setName("Outage Co " + UUID.randomUUID());
        c.setStatus(CompanyStatus.ACTIVE);
        return companyRepository.save(c);
    }

    private Product product(Company company, String name, ProductStatus status, boolean listed) {
        Product p = new Product();
        p.setCompany(company);
        p.setName(name);
        p.setPrice(new BigDecimal("15.00"));
        p.setStatus(status);
        p.setListed(listed);
        return productRepository.save(p);
    }
}
