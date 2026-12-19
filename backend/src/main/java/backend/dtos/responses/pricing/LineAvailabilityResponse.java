package backend.dtos.responses.pricing;

import java.math.BigDecimal;

/**
 * Whether one quoted line can be ordered as requested right now. Advisory: order creation
 * re-checks atomically and stays authoritative.
 *
 * @param index             the request line index
 * @param available         true when the line can be ordered (in stock, untracked stock,
 *                          backorder or pre-order)
 * @param availableQuantity whole units that can still be ordered when stock is short; otherwise null
 * @param reason            null when available, else one of the constants below
 * @param unitPrice         current price before promotions. Null when the line cannot be bought at
 *                          any quantity; such a line is also left out of the quote's totals
 * @param priceChanged      true when {@code unitPrice} differs from the request's expectedUnitPrice
 */
public record LineAvailabilityResponse(
        int index,
        boolean available,
        Integer availableQuantity,
        String reason,
        BigDecimal unitPrice,
        boolean priceChanged) {

    /** Missing, inactive, not for sale, or an invalid kit selection. */
    public static final String NOT_PURCHASABLE = "NOT_PURCHASABLE";
    public static final String VARIANT_REQUIRED = "VARIANT_REQUIRED";
    /** Priced in another currency than the quote. */
    public static final String CURRENCY_MISMATCH = "CURRENCY_MISMATCH";
    public static final String OUT_OF_STOCK = "OUT_OF_STOCK";
    public static final String INSUFFICIENT_STOCK = "INSUFFICIENT_STOCK";

    public static LineAvailabilityResponse ok(int index) {
        return new LineAvailabilityResponse(index, true, null, null, null, false);
    }

    public static LineAvailabilityResponse unavailable(int index, String reason) {
        return new LineAvailabilityResponse(index, false, null, reason, null, false);
    }

    public static LineAvailabilityResponse shortOfStock(int index, int availableQuantity) {
        return new LineAvailabilityResponse(index, false, availableQuantity,
                availableQuantity > 0 ? INSUFFICIENT_STOCK : OUT_OF_STOCK, null, false);
    }

    public LineAvailabilityResponse withPrice(BigDecimal price, BigDecimal expectedUnitPrice) {
        return new LineAvailabilityResponse(index, available, availableQuantity, reason, price,
                expectedUnitPrice != null && expectedUnitPrice.compareTo(price) != 0);
    }
}
