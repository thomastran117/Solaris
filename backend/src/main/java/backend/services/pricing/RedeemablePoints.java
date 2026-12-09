package backend.services.pricing;

/**
 * @param balance         points the buyer has with the program
 * @param maxPoints       most points that can be used on the cart; 0 when none can
 * @param pointValueCents value of one point
 */
public record RedeemablePoints(long balance, int maxPoints, int pointValueCents) {

    public static final RedeemablePoints NONE = new RedeemablePoints(0, 0, 0);

    /** The requested points, limited to what can be used. */
    public int limit(Integer requested) {
        return requested == null ? 0 : Math.min(requested, maxPoints);
    }

    public long valueCents(int points) {
        return (long) points * pointValueCents;
    }
}
