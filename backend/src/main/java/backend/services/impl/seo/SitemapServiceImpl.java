package backend.services.impl.seo;

import backend.dtos.responses.seo.CollectionSitemapEntry;
import backend.dtos.responses.seo.ProductSitemapEntry;
import backend.dtos.responses.seo.SitemapPageResponse;
import backend.exceptions.http.ResourceNotFoundException;
import backend.repositories.CollectionRepository;
import backend.repositories.MarketplaceProfileRepository;
import backend.repositories.ProductRepository;
import backend.services.intf.seo.SitemapService;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Sitemap feeds read PostgreSQL directly (not Elasticsearch): a sitemap must list exactly the
 * URLs that resolve publicly right now, so it uses the same visibility rules as the product and
 * collection detail endpoints. Hidden, unpublished, other-marketplace and suspended-vendor
 * listings never appear.
 */
@Service
public class SitemapServiceImpl implements SitemapService {

    /** The sitemap protocol allows 50,000 URLs per file; pages stay far below that. */
    public static final int MAX_PAGE_SIZE = 1000;

    private final ProductRepository productRepository;
    private final CollectionRepository collectionRepository;
    private final MarketplaceProfileRepository marketplaceProfileRepository;

    public SitemapServiceImpl(ProductRepository productRepository,
                              CollectionRepository collectionRepository,
                              MarketplaceProfileRepository marketplaceProfileRepository) {
        this.productRepository = productRepository;
        this.collectionRepository = collectionRepository;
        this.marketplaceProfileRepository = marketplaceProfileRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public SitemapPageResponse<ProductSitemapEntry> productEntries(UUID marketplaceId, int page, int size) {
        requireMarketplace(marketplaceId);
        return SitemapPageResponse.of(productRepository.findSitemapEntries(
                marketplaceId, PageRequest.of(page, Math.min(size, MAX_PAGE_SIZE))));
    }

    @Override
    @Transactional(readOnly = true)
    public SitemapPageResponse<CollectionSitemapEntry> collectionEntries(UUID marketplaceId, int page, int size) {
        requireMarketplace(marketplaceId);
        return SitemapPageResponse.of(collectionRepository.findSitemapEntries(
                marketplaceId, PageRequest.of(page, Math.min(size, MAX_PAGE_SIZE))));
    }

    private void requireMarketplace(UUID marketplaceId) {
        if (!marketplaceProfileRepository.existsByCompanyId(marketplaceId)) {
            throw new ResourceNotFoundException("Marketplace not found");
        }
    }
}
