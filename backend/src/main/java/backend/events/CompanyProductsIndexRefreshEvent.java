package backend.events;

import java.util.UUID;

/**
 * Published when a change affects the search projection of every product a company owns — for
 * example a marketplace vendor being suspended or reinstated, or a promotion rule that applies
 * company-wide. Enqueued set-based so no products are loaded into memory.
 *
 * @param companyId     the owning company
 * @param marketplaceId when non-null, only the company's listings on this marketplace are refreshed
 */
public record CompanyProductsIndexRefreshEvent(UUID companyId, UUID marketplaceId) {}
