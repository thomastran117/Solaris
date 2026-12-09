package backend.dtos.responses.pricing;

import java.math.BigDecimal;

/**
 * What a signed-in buyer can take off this cart, and what the quote already takes off.
 *
 * @param usablePoints      most points that can be used; send it as loyaltyPointsToRedeem
 * @param usablePointsValue what those points are worth
 * @param creditUsable      false when store credit cannot pay for this cart (gift cards, or a
 *                          currency other than USD)
 */
public record RewardsResponse(
        long pointsBalance,
        int usablePoints,
        BigDecimal usablePointsValue,
        int redeemedPoints,
        BigDecimal pointsDiscount,
        BigDecimal creditBalance,
        boolean creditUsable,
        BigDecimal creditApplied) {}
