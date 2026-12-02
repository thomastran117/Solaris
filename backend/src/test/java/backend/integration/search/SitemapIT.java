package backend.integration.search;

import backend.integration.AbstractIntegrationIT;
import backend.models.core.Collection;
import backend.models.core.Company;
import backend.models.core.MarketplaceProfile;
import backend.models.core.MarketplaceVendor;
import backend.models.core.Product;
import backend.models.core.User;
import backend.models.enums.CollectionStatus;
import backend.models.enums.CompanyStatus;
import backend.models.enums.ProductStatus;
import backend.models.enums.VendorStatus;
import backend.models.enums.VendorTier;
import backend.repositories.CollectionRepository;
import backend.repositories.CompanyRepository;
import backend.repositories.MarketplaceProfileRepository;
import backend.repositories.MarketplaceVendorRepository;
import backend.repositories.ProductRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.UUID;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * #95 sitemap feeds on PostgreSQL: only publicly reachable URLs, scoped to one marketplace.
 * Anonymous by design — the sitemap is fetched by the storefront server and crawlers.
 */
class SitemapIT extends AbstractIntegrationIT {

    @Autowired private CompanyRepository companyRepository;
    @Autowired private MarketplaceProfileRepository marketplaceProfileRepository;
    @Autowired private MarketplaceVendorRepository marketplaceVendorRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private CollectionRepository collectionRepository;

    @Test
    void productFeed_listsOnlyPublicListingsOfThisMarketplace() throws Exception {
        User owner = createActiveUser("sitemap-owner@example.com", "Password1!");
        Company marketplace = marketplace(owner, "Sitemap Market");
        Company otherMarketplace = marketplace(owner, "Other Market");
        Company vendor = company(owner, "Approved Vendor");
        vendor(marketplace, vendor, VendorStatus.APPROVED);
        Company suspended = company(owner, "Suspended Vendor");
        vendor(marketplace, suspended, VendorStatus.SUSPENDED);

        Product visible = product(vendor, marketplace.getId(), ProductStatus.ACTIVE, true, true);
        Product firstParty = product(marketplace, marketplace.getId(), ProductStatus.ACTIVE, true, true);
        product(vendor, marketplace.getId(), ProductStatus.DRAFT, true, true);          // unpublished
        product(vendor, marketplace.getId(), ProductStatus.DISCONTINUED, true, true);   // discontinued
        product(vendor, marketplace.getId(), ProductStatus.ACTIVE, true, false);        // hidden (listed=false)
        product(vendor, marketplace.getId(), ProductStatus.ACTIVE, false, true);        // not marketplace-listed
        product(vendor, otherMarketplace.getId(), ProductStatus.ACTIVE, true, true);    // other marketplace
        product(suspended, marketplace.getId(), ProductStatus.ACTIVE, true, true);      // suspended vendor

        mockMvc.perform(get("/marketplaces/{id}/sitemap/products", marketplace.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.entries", hasSize(2)))
                .andExpect(jsonPath("$.data.entries[*].id",
                        containsInAnyOrder(visible.getId().toString(), firstParty.getId().toString())))
                .andExpect(jsonPath("$.data.entries[0].lastModified").exists())
                .andExpect(jsonPath("$.data.totalElements").value(2));
    }

    @Test
    void productFeed_pages() throws Exception {
        User owner = createActiveUser("sitemap-paging@example.com", "Password1!");
        Company marketplace = marketplace(owner, "Paged Market");
        for (int i = 0; i < 3; i++) {
            product(marketplace, marketplace.getId(), ProductStatus.ACTIVE, true, true);
        }

        mockMvc.perform(get("/marketplaces/{id}/sitemap/products", marketplace.getId())
                        .param("page", "1").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.entries", hasSize(1)))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.totalPages").value(2));
    }

    @Test
    void collectionFeed_listsActiveCollectionsOfVendorsOnTheMarketplace() throws Exception {
        User owner = createActiveUser("sitemap-collections@example.com", "Password1!");
        Company marketplace = marketplace(owner, "Collection Market");
        Company vendor = company(owner, "Collection Vendor");
        product(vendor, marketplace.getId(), ProductStatus.ACTIVE, true, true);
        Company elsewhere = company(owner, "Elsewhere Vendor");
        collection(vendor, "summer-picks", CollectionStatus.ACTIVE);
        collection(vendor, "draft-picks", CollectionStatus.DRAFT);
        collection(elsewhere, "not-here", CollectionStatus.ACTIVE);
        // Marketplace-listed but not ACTIVE: the public /collections/{slug} lookup 404s for this
        // vendor, so the feed must not advertise its collections.
        Company inactive = company(owner, "Inactive Vendor");
        product(inactive, marketplace.getId(), ProductStatus.DRAFT, true, true);
        product(inactive, marketplace.getId(), ProductStatus.DISCONTINUED, true, true);
        collection(inactive, "unreachable-picks", CollectionStatus.ACTIVE);

        mockMvc.perform(get("/marketplaces/{id}/sitemap/collections", marketplace.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.entries", hasSize(1)))
                .andExpect(jsonPath("$.data.entries[0].slug").value("summer-picks"))
                .andExpect(jsonPath("$.data.totalElements").value(1));
    }

    @Test
    void unknownMarketplace_returns404_andOversizedPagesAreRejected() throws Exception {
        mockMvc.perform(get("/marketplaces/{id}/sitemap/products", UUID.randomUUID()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/marketplaces/{id}/sitemap/products", UUID.randomUUID()).param("size", "1001"))
                .andExpect(status().isBadRequest());
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private Company company(User owner, String name) {
        Company c = new Company();
        c.setOwner(owner);
        c.setName(name + " " + UUID.randomUUID().toString().substring(0, 8));
        c.setStatus(CompanyStatus.ACTIVE);
        return companyRepository.save(c);
    }

    private Company marketplace(User owner, String name) {
        Company c = company(owner, name);
        MarketplaceProfile profile = new MarketplaceProfile();
        profile.setCompany(c);
        profile.setSlug("mp-" + UUID.randomUUID().toString().substring(0, 8));
        marketplaceProfileRepository.save(profile);
        return c;
    }

    private void vendor(Company marketplace, Company vendorCompany, VendorStatus status) {
        MarketplaceVendor mv = new MarketplaceVendor();
        mv.setMarketplace(marketplace);
        mv.setVendorCompany(vendorCompany);
        mv.setTier(VendorTier.STANDARD);
        mv.setStatus(status);
        marketplaceVendorRepository.save(mv);
    }

    private Product product(Company company, UUID marketplaceId, ProductStatus status,
                            boolean marketplaceListed, boolean listed) {
        Product p = new Product();
        p.setCompany(company);
        p.setName("Sitemap Item");
        p.setPrice(new BigDecimal("10.00"));
        p.setStatus(status);
        p.setMarketplaceId(marketplaceId);
        p.setMarketplaceListed(marketplaceListed);
        p.setListed(listed);
        return productRepository.save(p);
    }

    private void collection(Company company, String slug, CollectionStatus status) {
        Collection c = new Collection();
        c.setCompany(company);
        c.setName(slug);
        c.setSlug(slug);
        c.setStatus(status);
        collectionRepository.save(c);
    }
}
