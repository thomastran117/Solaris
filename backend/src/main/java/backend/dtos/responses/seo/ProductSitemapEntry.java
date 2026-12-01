package backend.dtos.responses.seo;

import java.time.Instant;
import java.util.UUID;

/** One indexable product URL for the storefront sitemap. */
public record ProductSitemapEntry(UUID id, Instant lastModified) {}
