package backend.services.impl.products;

import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import backend.dtos.requests.pricing.PricingQuoteRequest;
import backend.dtos.requests.pricing.PricingQuoteRequest.Item;
import backend.dtos.responses.pricing.AppliedPromotionResponse;
import backend.dtos.responses.pricing.LineAvailabilityResponse;
import backend.dtos.responses.pricing.LineBreakdownResponse;
import backend.dtos.responses.pricing.PricingQuoteResponse;
import backend.exceptions.http.BadRequestException;
import backend.exceptions.http.ResourceNotFoundException;
import backend.models.core.Product;
import backend.models.core.ProductBundle;
import backend.models.core.ProductVariant;
import backend.models.enums.ProductStatus;
import backend.repositories.BundleRepository;
import backend.repositories.ProductRepository;
import backend.repositories.ProductVariantRepository;
import backend.repositories.UserRepository;
import backend.services.intf.pricing.PricingEngine;
import backend.services.intf.products.PricingQuoteService;
import backend.services.pricing.AppliedPromotion;
import backend.services.pricing.CartContext;
import backend.services.pricing.CartLine;
import backend.services.pricing.LineBreakdown;
import backend.services.pricing.PricingResult;
import backend.services.pricing.TaxDestination;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
public class PricingQuoteServiceImpl implements PricingQuoteService {

    private final PricingEngine pricingEngine;
    private final ProductRepository productRepository;
    private final ProductVariantRepository variantRepository;
    private final BundleRepository bundleRepository;
    private final UserRepository userRepository;

    public PricingQuoteServiceImpl(
            PricingEngine pricingEngine,
            ProductRepository productRepository,
            ProductVariantRepository variantRepository,
            BundleRepository bundleRepository,
            UserRepository userRepository) {
        this.pricingEngine = pricingEngine;
        this.productRepository = productRepository;
        this.variantRepository = variantRepository;
        this.bundleRepository = bundleRepository;
        this.userRepository = userRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public PricingQuoteResponse quote(PricingQuoteRequest request, UUID userId) {
        if (request.getItems() == null || request.getItems().isEmpty()) {
            throw new BadRequestException("items must contain at least one line");
        }

        List<CartLine> cartLines = new ArrayList<>(request.getItems().size());
        List<LineAvailabilityResponse> availability = new ArrayList<>(request.getItems().size());
        for (int i = 0; i < request.getItems().size(); i++) {
            Item item = request.getItems().get(i);

            if (item.getBundleId() != null) {
                ProductBundle bundle = bundleRepository.findById(item.getBundleId())
                        .orElseThrow(() -> new ResourceNotFoundException("Bundle not found: " + item.getBundleId()));
                if (bundle.getStatus() != ProductStatus.ACTIVE || !bundle.isListed()) {
                    throw new BadRequestException("Bundle " + item.getBundleId() + " is not available for purchase");
                }
                cartLines.add(new CartLine(
                        i,
                        null,
                        null,
                        item.getQuantity(),
                        bundle.getPrice(),
                        bundle.getCompany().getId(),
                        bundle.getId()));
                // Bundle stock depends on every component; order creation checks it atomically.
                availability.add(LineAvailabilityResponse.ok(i));
            } else {
                Product product = productRepository.findById(item.getProductId())
                        .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + item.getProductId()));

                // Same rule as order creation: ACTIVE is required, but a hidden (listed=false)
                // product stays purchasable by direct link, so it must be quotable too.
                if (product.getStatus() != ProductStatus.ACTIVE) {
                    throw new BadRequestException("Product " + item.getProductId() + " is not available for purchase");
                }

                BigDecimal unitPrice;
                UUID variantId = item.getVariantId();
                if (variantId != null) {
                    ProductVariant variant = variantRepository.findByIdAndProductId(variantId, product.getId())
                            .orElseThrow(() -> new ResourceNotFoundException("Variant not found: " + variantId));
                    unitPrice = variant.getPrice();
                    availability.add(!product.isPurchasable() || !variant.isPurchasable()
                            ? LineAvailabilityResponse.unavailable(i, LineAvailabilityResponse.NOT_PURCHASABLE)
                            : stockAvailability(i, item.getQuantity(), variant.getStock(),
                                    variant.isBackorderEnabled() || variant.isPreorderEnabled()));
                } else {
                    unitPrice = product.getPrice();
                    if (!product.isPurchasable()) {
                        availability.add(LineAvailabilityResponse.unavailable(i, LineAvailabilityResponse.NOT_PURCHASABLE));
                    } else if (variantRepository.existsByProductId(product.getId())) {
                        availability.add(LineAvailabilityResponse.unavailable(i, LineAvailabilityResponse.VARIANT_REQUIRED));
                    } else {
                        availability.add(stockAvailability(i, item.getQuantity(), product.getStock(),
                                product.isBackorderEnabled() || product.isPreorderEnabled()));
                    }
                }
                cartLines.add(new CartLine(
                        i,
                        product.getId(),
                        variantId,
                        item.getQuantity(),
                        unitPrice,
                        product.getCompany().getId(),
                        null));
            }
        }

        Set<UUID> segmentIds = userId != null
                ? new HashSet<>(userRepository.findSegmentIdsByUserId(userId))
                : Set.of();

        String currency = request.getCurrency() != null ? request.getCurrency() : "USD";
        // Tax destination is optional in a preview. Only build one when a country is supplied;
        // otherwise the engine returns zero tax (taxSource=NONE) rather than an estimate.
        TaxDestination destination = (request.getDestinationCountry() != null
                && !request.getDestinationCountry().isBlank())
                ? new TaxDestination(request.getDestinationCountry(), request.getDestinationState(),
                        request.getDestinationPostalCode())
                : null;
        CartContext ctx = new CartContext(
                cartLines,
                userId,
                segmentIds,
                currency,
                request.getCouponCode(),
                request.getShippingAmount(),
                Instant.now(),
                destination);

        PricingResult result = pricingEngine.quote(ctx);
        return toResponse(result, currency, availability);
    }

    /** Null stock = untracked; backorder/pre-order lines are always orderable. */
    static LineAvailabilityResponse stockAvailability(int index, int quantity, Integer stock, boolean oversellAllowed) {
        if (stock == null || oversellAllowed || stock >= quantity) {
            return LineAvailabilityResponse.ok(index);
        }
        return stock > 0
                ? new LineAvailabilityResponse(index, false, stock, LineAvailabilityResponse.INSUFFICIENT_STOCK)
                : new LineAvailabilityResponse(index, false, 0, LineAvailabilityResponse.OUT_OF_STOCK);
    }

    private PricingQuoteResponse toResponse(PricingResult r, String currency, List<LineAvailabilityResponse> availability) {
        List<LineBreakdownResponse> lines = new ArrayList<>(r.lines().size());
        for (LineBreakdown lb : r.lines()) {
            lines.add(new LineBreakdownResponse(
                    lb.index(),
                    lb.productId(),
                    lb.variantId(),
                    lb.quantity(),
                    lb.unitBasePrice(),
                    lb.savings(),
                    lb.effectiveLineTotal(),
                    lb.appliedRuleIds(),
                    lb.bundleId()));
        }
        List<AppliedPromotionResponse> applied = new ArrayList<>(r.appliedPromotions().size());
        for (AppliedPromotion ap : r.appliedPromotions()) {
            applied.add(new AppliedPromotionResponse(
                    ap.ruleId(), ap.name(), ap.ruleType(), ap.savings(), ap.fundedByCompanyId()));
        }
        return new PricingQuoteResponse(
                lines,
                applied,
                r.subtotal(),
                r.promotionSavings(),
                r.couponSavings(),
                r.appliedCouponCode(),
                r.shippingAmount(),
                r.shippingSavings(),
                r.taxableAmount(),
                r.taxRate(),
                r.taxAmount(),
                r.taxSource(),
                r.finalTotal(),
                currency,
                r.warnings(),
                availability);
    }
}
