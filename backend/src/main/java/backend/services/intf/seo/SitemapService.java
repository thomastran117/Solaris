package backend.services.intf.seo;

import backend.dtos.responses.seo.CollectionSitemapEntry;
import backend.dtos.responses.seo.ProductSitemapEntry;
import backend.dtos.responses.seo.SitemapPageResponse;

import java.util.UUID;

/** Indexable public URLs of a marketplace storefront, paged for sitemap generation. */
public interface SitemapService {

    SitemapPageResponse<ProductSitemapEntry> productEntries(UUID marketplaceId, int page, int size);

    SitemapPageResponse<CollectionSitemapEntry> collectionEntries(UUID marketplaceId, int page, int size);
}
