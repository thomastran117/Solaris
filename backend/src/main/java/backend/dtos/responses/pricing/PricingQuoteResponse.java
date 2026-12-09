package backend.dtos.responses.pricing;

import backend.models.enums.TaxSource;

import java.math.BigDecimal;
import java.util.List;

public record PricingQuoteResponse(
        List<LineBreakdownResponse> lines,
        List<AppliedPromotionResponse> appliedPromotions,
        BigDecimal subtotal,
        BigDecimal promotionSavings,
        BigDecimal couponSavings,
        String appliedCouponCode,
        BigDecimal shippingAmount,
        BigDecimal shippingSavings,
        BigDecimal taxableAmount,
        BigDecimal taxRate,
        BigDecimal taxAmount,
        TaxSource taxSource,
        /** Premium member discount, already taken off {@code finalTotal}. */
        BigDecimal premiumDiscount,
        /** Null without a signed-in buyer. */
        RewardsResponse rewards,
        /** Amount to charge, after points and store credit. */
        BigDecimal finalTotal,
        String currency,
        List<String> warnings,
        /** One entry per request line, in request order — see {@link LineAvailabilityResponse}. */
        List<LineAvailabilityResponse> availability
) {}
