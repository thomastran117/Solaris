package backend.services.pricing;

import backend.models.enums.TaxSource;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CheckoutTotalsTest {

    @Test
    void premiumDiscount_isFivePercentOfTheGoodsOnly() {
        // 100 goods + 10 shipping + 8 tax
        CheckoutTotals totals = CheckoutTotals.of(pricing("118.00", "10.00", "8.00"), true, 0L, BigDecimal.ZERO);

        assertEquals(500L, totals.premiumDiscountCents());
        assertEquals(new BigDecimal("113.00"), totals.finalTotal());
    }

    @Test
    void loyaltyIsTakenOffBeforeThePremiumDiscount() {
        CheckoutTotals totals = CheckoutTotals.of(pricing("100.00", "0.00", "0.00"), true, 2000L, BigDecimal.ZERO);

        assertEquals(400L, totals.premiumDiscountCents());
        assertEquals(new BigDecimal("76.00"), totals.finalTotal());
    }

    @Test
    void discountsNeverGoBelowZero() {
        assertEquals(0, CheckoutTotals.of(pricing("5.00", null, null), true, 900L, BigDecimal.ZERO).finalTotal().signum());
    }

    @Test
    void regularBuyersPayTheEngineTotal() {
        assertEquals(new CheckoutTotals(new BigDecimal("100.00"), 0L, 0L),
                CheckoutTotals.of(pricing("100.00", "0.00", "0.00"), false, 0L, BigDecimal.ZERO));
    }

    @Test
    void giftCardsGetNoPremiumDiscount() {
        CheckoutTotals totals = CheckoutTotals.of(pricing("100.00", "0.00", "0.00"), true, 0L, new BigDecimal("60.00"));

        assertEquals(200L, totals.premiumDiscountCents());
    }

    @Test
    void creditLeavesNothingOrEnoughToCharge() {
        CheckoutTotals totals = new CheckoutTotals(new BigDecimal("100.00"), 0L, 0L);

        assertEquals(new CheckoutTotals(new BigDecimal("0.00"), 0L, 10000L), totals.payWithCredit(12000L, 50L));
        assertEquals(new CheckoutTotals(new BigDecimal("70.00"), 0L, 3000L), totals.payWithCredit(3000L, 50L));
        assertEquals(new CheckoutTotals(new BigDecimal("0.50"), 0L, 9950L), totals.payWithCredit(9980L, 50L));
        assertEquals(0L, new CheckoutTotals(new BigDecimal("0.40"), 0L, 0L).payWithCredit(30L, 50L).creditAppliedCents());
    }

    private static PricingResult pricing(String total, String shipping, String tax) {
        return new PricingResult(List.of(), List.of(), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, null,
                shipping != null ? new BigDecimal(shipping) : null, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                tax != null ? new BigDecimal(tax) : null, TaxSource.NONE, new BigDecimal(total), List.of());
    }
}
