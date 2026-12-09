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
        CheckoutTotals totals = CheckoutTotals.of(pricing("118.00", "10.00", "8.00"), true, 0L);

        assertEquals(500L, totals.premiumDiscountCents());
        assertEquals(new BigDecimal("113.00"), totals.finalTotal());
    }

    @Test
    void loyaltyIsTakenOffBeforeThePremiumDiscount() {
        CheckoutTotals totals = CheckoutTotals.of(pricing("100.00", "0.00", "0.00"), true, 2000L);

        assertEquals(400L, totals.premiumDiscountCents());
        assertEquals(new BigDecimal("76.00"), totals.finalTotal());
    }

    @Test
    void discountsNeverGoBelowZero() {
        assertEquals(0, CheckoutTotals.of(pricing("5.00", null, null), true, 900L).finalTotal().signum());
    }

    @Test
    void regularBuyersPayTheEngineTotal() {
        assertEquals(new CheckoutTotals(new BigDecimal("100.00"), 0L),
                CheckoutTotals.of(pricing("100.00", "0.00", "0.00"), false, 0L));
    }

    private static PricingResult pricing(String total, String shipping, String tax) {
        return new PricingResult(List.of(), List.of(), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, null,
                shipping != null ? new BigDecimal(shipping) : null, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                tax != null ? new BigDecimal(tax) : null, TaxSource.NONE, new BigDecimal(total), List.of());
    }
}
