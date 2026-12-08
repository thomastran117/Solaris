package backend.dtos.responses.seo;

import java.time.Instant;

/** One indexable collection URL for the storefront sitemap. */
public record CollectionSitemapEntry(String slug, Instant lastModified) {}
