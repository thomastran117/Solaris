package backend.dtos.responses.pricing;

/**
 * Whether one quoted line can be ordered as requested right now. Advisory: order creation
 * re-checks atomically and stays authoritative.
 *
 * @param index             the request line index
 * @param available         true when the line can be ordered (in stock, untracked stock,
 *                          backorder or pre-order)
 * @param availableQuantity units on hand when stock is tracked and short; otherwise null
 * @param reason            null when available, else NOT_PURCHASABLE, VARIANT_REQUIRED,
 *                          OUT_OF_STOCK or INSUFFICIENT_STOCK
 */
public record LineAvailabilityResponse(int index, boolean available, Integer availableQuantity, String reason) {

    public static final String NOT_PURCHASABLE = "NOT_PURCHASABLE";
    public static final String VARIANT_REQUIRED = "VARIANT_REQUIRED";
    public static final String OUT_OF_STOCK = "OUT_OF_STOCK";
    public static final String INSUFFICIENT_STOCK = "INSUFFICIENT_STOCK";

    public static LineAvailabilityResponse ok(int index) {
        return new LineAvailabilityResponse(index, true, null, null);
    }

    public static LineAvailabilityResponse unavailable(int index, String reason) {
        return new LineAvailabilityResponse(index, false, null, reason);
    }
}
