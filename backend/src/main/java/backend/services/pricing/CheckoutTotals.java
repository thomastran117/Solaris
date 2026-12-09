package backend.services.pricing;

import backend.utils.MoneyUtil;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * What the buyer pays once the discounts outside the pricing engine are taken off. Both the quote
 * and order creation use it, so the total shown and the total charged cannot drift apart.
 *
 * @param finalTotal           amount to charge to the card
 * @param premiumDiscountCents the Premium member discount included in {@code finalTotal}
 * @param creditAppliedCents   store credit paying for the rest of the order
 */
public record CheckoutTotals(BigDecimal finalTotal, long premiumDiscountCents, long creditAppliedCents) {

    private static final BigDecimal PREMIUM_RATE = new BigDecimal("0.05");

    /**
     * Takes loyalty points off first, then 5% of the goods for Premium members. Tax and shipping are
     * left out of that 5%, so the discount never eats into collected sales tax. So are gift cards:
     * they are money, and selling them at 95% would give members free credit.
     */
    public static CheckoutTotals of(PricingResult pricing, boolean premium, long loyaltyDiscountCents,
                                    BigDecimal giftCards) {
        BigDecimal total = pricing.finalTotal()
                .subtract(MoneyUtil.fromCents(loyaltyDiscountCents))
                .max(BigDecimal.ZERO);
        if (!premium) {
            return new CheckoutTotals(total, 0L, 0L);
        }
        BigDecimal goods = total
                .subtract(orZero(pricing.taxAmount()))
                .subtract(orZero(pricing.shippingAmount()))
                .subtract(giftCards)
                .max(BigDecimal.ZERO);
        BigDecimal discount = goods.multiply(PREMIUM_RATE).setScale(2, RoundingMode.HALF_UP);
        return new CheckoutTotals(total.subtract(discount), MoneyUtil.toCents(discount), 0L);
    }

    /**
     * Pays with as much store credit as possible. Either nothing is left for the card, or at least
     * the smallest amount the card can be charged.
     */
    public CheckoutTotals payWithCredit(long availableCents, long minimumChargeCents) {
        long total = MoneyUtil.toCents(finalTotal);
        long credit = Math.min(availableCents, total);
        if (credit < total) {
            credit = Math.max(0L, Math.min(credit, total - minimumChargeCents));
        }
        return new CheckoutTotals(MoneyUtil.fromCents(total - credit), premiumDiscountCents, credit);
    }

    /**
     * Value of the lines a loyalty program covers: its company's own, and those listed on its
     * marketplace. One seller's points must not pay for another seller's goods.
     */
    public static long loyaltyEligibleCents(UUID companyId, List<CartLine> lines, PricingResult pricing) {
        Set<Integer> covered = lines.stream()
                .filter(line -> companyId.equals(line.companyId()) || companyId.equals(line.marketplaceId()))
                .map(CartLine::index)
                .collect(Collectors.toSet());
        return MoneyUtil.toCents(pricing.lines().stream()
                .filter(line -> covered.contains(line.index()))
                .map(LineBreakdown::effectiveLineTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    private static BigDecimal orZero(BigDecimal amount) {
        return amount != null ? amount : BigDecimal.ZERO;
    }
}
