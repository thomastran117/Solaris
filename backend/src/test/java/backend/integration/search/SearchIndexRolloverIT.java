package backend.integration.search;

import backend.integration.fullinfra.AbstractSearchKafkaIT;
import backend.kafka.workers.IndexVersionManager;
import backend.kafka.workers.ProductIndexingService;
import backend.models.core.Company;
import backend.models.core.Product;
import backend.models.core.User;
import backend.models.enums.ProductStatus;
import backend.models.enums.UserRole;
import backend.repositories.CompanyRepository;
import backend.repositories.ProductRepository;
import backend.repositories.search.ProductSearchRepository;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * #96 — the admin reindex against real Elasticsearch with index versioning <b>enabled</b>: the
 * product index is rebuilt from PostgreSQL into a fresh versioned index and the alias swapped.
 *
 * <p>The shared full-infrastructure base pre-creates plain concrete indices (versioning off).
 * This class replaces them with the production alias layout ({@code products} → {@code
 * products_v1}) before each test and restores the plain indices afterwards, so other classes
 * sharing the container are unaffected.
 */
@TestPropertySource(properties = "app.elasticsearch.versioning.enabled=true")
class SearchIndexRolloverIT extends AbstractSearchKafkaIT {

    @Autowired private IndexVersionManager indexVersionManager;
    @Autowired private ProductIndexingService productIndexingService;
    @Autowired private ProductSearchRepository productSearchRepository;
    @Autowired private CompanyRepository companyRepository;
    @Autowired private ProductRepository productRepository;

    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void useVersionedAliases() throws Exception {
        deleteSearchIndices();
        indexVersionManager.ensureIndexExists("products");
        indexVersionManager.ensureIndexExists("bundles");
    }

    @AfterEach
    void restorePlainIndices() throws Exception {
        deleteSearchIndices();
        createSearchIndices(esBaseUrl);
    }

    @Test
    void reindex_rebuildsFromPostgres_swapsTheAlias_andDropsStaleDocuments() throws Exception {
        User admin = createActiveUser("rollover-admin@example.com", "Password1!");
        admin.setRole(UserRole.ADMIN);
        userRepository.save(admin);
        Company company = company(admin);
        Product kept = product(company, "Rollover Keeper");
        Product removed = product(company, "Rollover Ghost");

        productIndexingService.syncProducts(List.of(kept.getId(), removed.getId()));
        assertThat(productSearchRepository.findById(removed.getId())).isPresent();

        // Delete the row behind the indexer's back: the document is now stale.
        jdbcTemplate.update("DELETE FROM products WHERE id = ?", removed.getId());

        String auth = bearer(accessTokenFor(admin));
        String started = mockMvc.perform(post("/admin/search/reindex").header("Authorization", auth))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        String jobId = objectMapper.readTree(started).path("data").path("jobId").asText();

        JsonNode job = await(Duration.ofSeconds(60), () -> objectMapper.readTree(
                        mockMvc.perform(get("/admin/search/reindex/{id}", jobId).header("Authorization", auth))
                                .andReturn().getResponse().getContentAsString()).path("data"),
                j -> !"RUNNING".equals(j.path("status").asText()));
        assertThat(job.path("status").asText()).as("job: %s", job).isEqualTo("COMPLETED");
        assertThat(job.path("mode").asText()).isEqualTo("ROLLOVER");

        // The alias now serves the rebuilt index…
        assertThat(esGet("/_alias/products")).contains("\"products_v2\"").doesNotContain("\"products_v1\"");
        // …which holds the live product and not the stale one.
        assertThat(productSearchRepository.findById(kept.getId())).isPresent();
        assertThat(productSearchRepository.findById(removed.getId())).isEmpty();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT version FROM index_versions WHERE alias = 'products'", Integer.class)).isEqualTo(2);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private Company company(User owner) {
        Company c = new Company();
        c.setOwner(owner);
        c.setName("Rollover Co " + UUID.randomUUID());
        return companyRepository.save(c);
    }

    private Product product(Company company, String name) {
        Product p = new Product();
        p.setCompany(company);
        p.setName(name);
        p.setPrice(new BigDecimal("12.00"));
        p.setStatus(ProductStatus.ACTIVE);
        return productRepository.save(p);
    }

    private String esGet(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(esBaseUrl + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString()).body();
    }

    /** Deletes products/bundles in either layout (concrete index, or alias + versioned indices). */
    private void deleteSearchIndices() throws Exception {
        String listing = esGet("/_cat/indices?h=index&format=json");
        for (JsonNode row : objectMapper.readTree(listing)) {
            String index = row.path("index").asText();
            if (index.equals("products") || index.equals("bundles")
                    || index.startsWith("products_v") || index.startsWith("bundles_v")) {
                http.send(HttpRequest.newBuilder(URI.create(esBaseUrl + "/" + index)).DELETE().build(),
                        HttpResponse.BodyHandlers.ofString());
            }
        }
    }
}
