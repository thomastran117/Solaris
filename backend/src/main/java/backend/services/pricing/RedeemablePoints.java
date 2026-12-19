package backend.services.pricing;

import java.util.function.LongUnaryOperator;

/**
 * @param balance         points the buyer has with the program
 * @param maxPoints       most points that can be used on the cart; 0 when none can
 * @param minPoints       fewest points the program lets a buyer use
 * @param pointValueCents value of one point
 */
public record RedeemablePoints(long balance, int maxPoints, int minPoints, int pointValueCents) {

    public static final RedeemablePoints NONE = new RedeemablePoints(0, 0, 0, 0);

    /**
     * The most points, up to {@code wanted}, that leave either nothing to pay or enough to charge.
     *
     * @param totalAfter total in cents after a points discount in cents
     */
    public int limit(int wanted, LongUnaryOperator totalAfter, long minimumChargeCents) {
        int points = Math.min(wanted, maxPoints);
        while (points > 0 && points >= minPoints) {
            long total = totalAfter.applyAsLong(valueCents(points));
            if (total == 0 || total >= minimumChargeCents) return points;
            // Each point given up adds at most its own value to the total.
            points -= (int) Math.ceilDiv(minimumChargeCents - total, pointValueCents);
        }
        return 0;
    }

    public long valueCents(int points) {
        return (long) points * pointValueCents;
    }
}
