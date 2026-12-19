package backend.services.pricing;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * One line item in the pricing request. Prices are server-authoritative — callers pass
 * only (productId, variantId?, quantity) for products or (bundleId, quantity) for bundles;
 * the engine resolves the current unit price from the repository before constructing a CartLine.
 *
 * <p>Product lines set {@code productId}, bundle lines {@code bundleId}, and kit lines neither.
 *
 * @param index          stable 0-based position in the original request, used for breakdowns
 * @param productId      owning product; null for bundle lines
 * @param variantId      optional variant; when present, overrides the product-level price; null for bundle lines
 * @param quantity       &ge; 1
 * @param unitBasePrice  pre-promotion unit price
 * @param companyId      owning company (used to scope rule candidates)
 * @param bundleId       owning bundle; null for product lines
 * @param marketplaceId  marketplace operator's company when the product is listed there, else null;
 *                       its coupons cover the line too
 */
public record CartLine(
        int index,
        UUID productId,
        UUID variantId,
        int quantity,
        BigDecimal unitBasePrice,
        UUID companyId,
        UUID bundleId,
        UUID marketplaceId
) {
    /** A line that is not listed on a marketplace. */
    public CartLine(int index, UUID productId, UUID variantId, int quantity, BigDecimal unitBasePrice,
                    UUID companyId, UUID bundleId) {
        this(index, productId, variantId, quantity, unitBasePrice, companyId, bundleId, null);
    }
}
