package backend.services.pricing;

import backend.utils.MoneyUtil;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * What the buyer pays once the discounts outside the pricing engine are taken off. Both the quote
 * and order creation use it, so the total shown and the total charged cannot drift apart.
 *
 * @param finalTotal           amount to charge
 * @param premiumDiscountCents the Premium member discount included in {@code finalTotal}
 */
public record CheckoutTotals(BigDecimal finalTotal, long premiumDiscountCents) {

    private static final BigDecimal PREMIUM_RATE = new BigDecimal("0.05");

    /**
     * Takes loyalty points off first, then 5% of the goods for Premium members. Tax and shipping are
     * left out of that 5%, so the discount never eats into collected sales tax.
     */
    public static CheckoutTotals of(PricingResult pricing, boolean premium, long loyaltyDiscountCents) {
        BigDecimal total = pricing.finalTotal()
                .subtract(MoneyUtil.fromCents(loyaltyDiscountCents))
                .max(BigDecimal.ZERO);
        if (!premium) {
            return new CheckoutTotals(total, 0L);
        }
        BigDecimal goods = total
                .subtract(orZero(pricing.taxAmount()))
                .subtract(orZero(pricing.shippingAmount()))
                .max(BigDecimal.ZERO);
        BigDecimal discount = goods.multiply(PREMIUM_RATE).setScale(2, RoundingMode.HALF_UP);
        return new CheckoutTotals(total.subtract(discount), MoneyUtil.toCents(discount));
    }

    private static BigDecimal orZero(BigDecimal amount) {
        return amount != null ? amount : BigDecimal.ZERO;
    }
}
