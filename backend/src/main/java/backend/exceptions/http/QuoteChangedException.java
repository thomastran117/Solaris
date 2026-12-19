package backend.exceptions.http;

/**
 * 409 {@code QUOTE_CHANGED}: the order would cost something else than the total the buyer agreed to.
 * Nothing was reserved or charged.
 */
public class QuoteChangedException extends ConflictException {

    private final long totalCents;

    public QuoteChangedException(long totalCents) {
        super("The order total has changed. Please review it and try again.");
        this.totalCents = totalCents;
    }

    public long getTotalCents() {
        return totalCents;
    }
}
