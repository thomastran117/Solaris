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
import backend.dtos.responses.pricing.RewardsResponse;
import backend.exceptions.http.BadRequestException;
import backend.models.core.BundleItem;
import backend.models.core.Product;
import backend.models.core.ProductBundle;
import backend.models.core.ProductKit;
import backend.models.core.ProductVariant;
import backend.models.enums.ProductStatus;
import backend.models.enums.ProductType;
import backend.models.enums.UserTier;
import backend.repositories.BundleRepository;
import backend.repositories.InventoryLocationRepository;
import backend.repositories.ProductKitRepository;
import backend.repositories.ProductRepository;
import backend.repositories.ProductVariantRepository;
import backend.repositories.UserRepository;
import backend.services.intf.customers.CustomerCreditService;
import backend.services.intf.pricing.PricingEngine;
import backend.services.intf.products.PricingQuoteService;
import backend.services.intf.promotions.LoyaltyService;
import backend.services.pricing.AppliedPromotion;
import backend.services.pricing.CartContext;
import backend.services.pricing.CartLine;
import backend.services.pricing.CheckoutTotals;
import backend.services.pricing.KitPricing;
import backend.services.pricing.LineBreakdown;
import backend.services.pricing.PricingResult;
import backend.services.pricing.RedeemablePoints;
import backend.services.pricing.TaxDestination;
import backend.utils.MoneyUtil;
import backend.utils.StripeMinimum;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongUnaryOperator;

@Service
public class PricingQuoteServiceImpl implements PricingQuoteService {

    private final PricingEngine pricingEngine;
    private final ProductRepository productRepository;
    private final ProductVariantRepository variantRepository;
    private final BundleRepository bundleRepository;
    private final ProductKitRepository kitRepository;
    private final InventoryLocationRepository locationRepository;
    private final LoyaltyService loyaltyService;
    private final CustomerCreditService creditService;
    private final UserRepository userRepository;

    public PricingQuoteServiceImpl(
            PricingEngine pricingEngine,
            ProductRepository productRepository,
            ProductVariantRepository variantRepository,
            BundleRepository bundleRepository,
            ProductKitRepository kitRepository,
            InventoryLocationRepository locationRepository,
            LoyaltyService loyaltyService,
            CustomerCreditService creditService,
            UserRepository userRepository) {
        this.pricingEngine = pricingEngine;
        this.productRepository = productRepository;
        this.variantRepository = variantRepository;
        this.bundleRepository = bundleRepository;
        this.kitRepository = kitRepository;
        this.locationRepository = locationRepository;
        this.loyaltyService = loyaltyService;
        this.creditService = creditService;
        this.userRepository = userRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public PricingQuoteResponse quote(PricingQuoteRequest request, UUID userId) {
        if (request.getItems() == null || request.getItems().isEmpty()) {
            throw new BadRequestException("items must contain at least one line");
        }

        String currency = request.getCurrency() != null ? request.getCurrency() : "USD";
        if (!MoneyUtil.isCentCurrency(currency)) {
            throw new BadRequestException("Currency " + currency + " is not supported");
        }

        List<Line> lines = new ArrayList<>(request.getItems().size());
        for (Item item : request.getItems()) {
            lines.add(resolve(lines.size(), item, currency));
        }
        List<CartLine> cartLines = lines.stream()
                .filter(line -> line.rejection() == null)
                .map(Line::cartLine)
                .toList();

        Set<UUID> segmentIds = userId != null
                ? new HashSet<>(userRepository.findSegmentIdsByUserId(userId))
                : Set.of();

        // Tax destination is optional in a preview. Only build one when a country is supplied;
        // otherwise the engine returns zero tax (taxSource=NONE) rather than an estimate.
        TaxDestination destination = null;
        if (request.getPickupLocationId() != null) {
            destination = locationRepository.findById(request.getPickupLocationId())
                    .map(store -> new TaxDestination(store.getCountry(), store.getStateProvince(), store.getPostalCode()))
                    .orElse(null);
        } else if (request.getDestinationCountry() != null && !request.getDestinationCountry().isBlank()) {
            destination = new TaxDestination(request.getDestinationCountry(), request.getDestinationState(),
                    request.getDestinationPostalCode());
        }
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
        boolean premium = userId != null && userRepository.findById(userId)
                .map(user -> user.getTier() == UserTier.PREMIUM)
                .orElse(false);
        BigDecimal giftCards = result.lines().stream()
                .filter(line -> lines.get(line.index()).giftCard())
                .map(LineBreakdown::effectiveLineTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        // Same rule as order creation: gift cards cannot be bought with points or credit.
        boolean rewardsAllowed = userId != null && giftCards.signum() == 0 && !cartLines.isEmpty();

        RedeemablePoints points = RedeemablePoints.NONE;
        if (rewardsAllowed) {
            UUID loyaltyCompanyId = loyaltyCompanyId(cartLines);
            points = loyaltyService.getRedeemablePoints(userId, loyaltyCompanyId,
                    CheckoutTotals.loyaltyEligibleCents(loyaltyCompanyId, cartLines, result));
        }
        LongUnaryOperator totalAfter = discountCents -> MoneyUtil.toCents(
                CheckoutTotals.of(result, premium, discountCents, giftCards).finalTotal());
        long minimumCharge = StripeMinimum.cents(currency);
        int usablePoints = points.limit(points.maxPoints(), totalAfter, minimumCharge);
        int redeemedPoints = request.getLoyaltyPointsToRedeem() == null ? 0
                : points.limit(request.getLoyaltyPointsToRedeem(), totalAfter, minimumCharge);
        CheckoutTotals totals = CheckoutTotals.of(result, premium, points.valueCents(redeemedPoints), giftCards);

        boolean creditUsable = rewardsAllowed && "USD".equalsIgnoreCase(currency);
        long creditCents = userId != null ? creditService.getSpendableCents(userId) : 0L;
        if (creditUsable && Boolean.TRUE.equals(request.getUseStoreCredit())) {
            totals = totals.payWithCredit(creditCents, minimumCharge);
        }
        RewardsResponse rewards = userId == null ? null : new RewardsResponse(
                points.balance(),
                usablePoints,
                MoneyUtil.fromCents(points.valueCents(usablePoints)),
                redeemedPoints,
                MoneyUtil.fromCents(points.valueCents(redeemedPoints)),
                MoneyUtil.fromCents(creditCents),
                creditUsable,
                MoneyUtil.fromCents(totals.creditAppliedCents()));
        return toResponse(result, totals, rewards, currency, availability(lines, request.getItems()));
    }

    /** Same choice as order creation: the first product decides, then bundles, then kits. */
    private static UUID loyaltyCompanyId(List<CartLine> lines) {
        return lines.stream()
                .min(Comparator.comparingInt(line -> line.productId() != null ? 0 : line.bundleId() != null ? 1 : 2))
                .map(line -> line.marketplaceId() != null ? line.marketplaceId() : line.companyId())
                .orElseThrow();
    }

    private record StockKey(UUID productId, UUID variantId) {}

    /** {@code stock} on hand (null = untracked) and the units one line unit takes from it. */
    private record StockNeed(Integer stock, int perUnit) {}

    /** A request line: either a {@code rejection} reason, or everything needed to price and stock it. */
    private record Line(int index, String rejection, CartLine cartLine, Map<StockKey, StockNeed> needs,
                        boolean oversellAllowed, boolean giftCard) {
        static Line rejected(int index, String reason) {
            return new Line(index, reason, null, Map.of(), false, false);
        }
    }

    /** Applies order creation's rules, but reports a line that fails them instead of failing the quote. */
    private Line resolve(int index, Item item, String currency) {
        if (item.getBundleId() != null) return resolveBundle(index, item, currency);
        if (item.getKitId() != null) return resolveKit(index, item, currency);
        return resolveProduct(index, item, currency);
    }

    private Line resolveProduct(int index, Item item, String currency) {
        Product product = productRepository.findById(item.getProductId()).orElse(null);
        // ACTIVE is required, but a hidden (listed=false) product stays purchasable by direct link.
        if (product == null || product.getStatus() != ProductStatus.ACTIVE || !product.isPurchasable()) {
            return Line.rejected(index, LineAvailabilityResponse.NOT_PURCHASABLE);
        }
        if (!currency.equalsIgnoreCase(product.getCurrency())) {
            return Line.rejected(index, LineAvailabilityResponse.CURRENCY_MISMATCH);
        }
        ProductVariant variant = null;
        if (item.getVariantId() != null) {
            variant = variantRepository.findByIdAndProductId(item.getVariantId(), product.getId()).orElse(null);
            if (variant == null || !variant.isPurchasable()) {
                return Line.rejected(index, LineAvailabilityResponse.NOT_PURCHASABLE);
            }
        } else if (variantRepository.existsByProductId(product.getId())) {
            return Line.rejected(index, LineAvailabilityResponse.VARIANT_REQUIRED);
        }

        // Gift cards have no stock, and are sold at the product price even when a variant is named.
        boolean giftCard = product.getProductType() == ProductType.GIFT_CARD;
        if (giftCard) variant = null;
        CartLine cartLine = new CartLine(
                index,
                product.getId(),
                variant != null ? variant.getId() : null,
                item.getQuantity(),
                variant != null ? variant.getPrice() : product.getPrice(),
                product.getCompany().getId(),
                null,
                product.getMarketplaceId());
        Map<StockKey, StockNeed> needs = new HashMap<>();
        if (!giftCard) addNeed(needs, product, variant, 1);
        boolean oversell = variant != null
                ? oversellAllowed(variant.isBackorderEnabled(), variant.isPreorderEnabled(), product)
                : oversellAllowed(product.isBackorderEnabled(), product.isPreorderEnabled(), product);
        return new Line(index, null, cartLine, needs, oversell, giftCard);
    }

    private Line resolveBundle(int index, Item item, String currency) {
        ProductBundle bundle = bundleRepository.findById(item.getBundleId()).orElse(null);
        if (bundle == null || bundle.getStatus() != ProductStatus.ACTIVE || !bundle.isListed()) {
            return Line.rejected(index, LineAvailabilityResponse.NOT_PURCHASABLE);
        }
        if (!currency.equalsIgnoreCase(bundle.getCurrency())) {
            return Line.rejected(index, LineAvailabilityResponse.CURRENCY_MISMATCH);
        }
        Map<StockKey, StockNeed> needs = new HashMap<>();
        for (BundleItem component : bundle.getItems()) {
            Product product = component.getProduct();
            ProductVariant variant = component.getVariant();
            if (product.getStatus() != ProductStatus.ACTIVE || !product.isPurchasable()
                    || (variant != null && !variant.isPurchasable())) {
                return Line.rejected(index, LineAvailabilityResponse.NOT_PURCHASABLE);
            }
            addNeed(needs, product, variant, component.getQuantity());
        }
        CartLine cartLine = new CartLine(index, null, null, item.getQuantity(), bundle.getPrice(),
                bundle.getCompany().getId(), bundle.getId());
        return new Line(index, null, cartLine, needs,
                bundle.isPreorderEnabled() && bundle.getCompany().isPreordersEnabled(), false);
    }

    private Line resolveKit(int index, Item item, String currency) {
        ProductKit kit = kitRepository.findById(item.getKitId()).orElse(null);
        if (kit == null || kit.getStatus() != ProductStatus.ACTIVE || !kit.isListed()) {
            return Line.rejected(index, LineAvailabilityResponse.NOT_PURCHASABLE);
        }
        if (!currency.equalsIgnoreCase(kit.getCurrency())) {
            return Line.rejected(index, LineAvailabilityResponse.CURRENCY_MISMATCH);
        }
        KitPricing pricing;
        try {
            pricing = KitPricing.resolve(kit, item.getKitSelections() != null ? item.getKitSelections() : List.of());
        } catch (BadRequestException e) {
            return Line.rejected(index, LineAvailabilityResponse.NOT_PURCHASABLE);
        }
        Map<StockKey, StockNeed> needs = new HashMap<>();
        for (KitPricing.Component component : pricing.components()) {
            addNeed(needs, component.product(), component.variant(), component.quantity());
        }
        CartLine cartLine = new CartLine(index, null, null, item.getQuantity(), pricing.unitPrice(),
                kit.getCompany().getId(), null);
        return new Line(index, null, cartLine, needs, false, false);
    }

    private static void addNeed(Map<StockKey, StockNeed> needs, Product product, ProductVariant variant, int perUnit) {
        needs.merge(
                new StockKey(product.getId(), variant != null ? variant.getId() : null),
                new StockNeed(variant != null ? variant.getStock() : product.getStock(), perUnit),
                (a, b) -> new StockNeed(a.stock(), a.perUnit() + b.perUnit()));
    }

    /**
     * Takes stock the way order creation does: identical product lines together, then bundles, then
     * kits, each from what the earlier lines left. A line that oversells takes nothing.
     */
    private static List<LineAvailabilityResponse> availability(List<Line> lines, List<Item> items) {
        LineAvailabilityResponse[] out = new LineAvailabilityResponse[lines.size()];
        Map<StockKey, List<Line>> products = new LinkedHashMap<>();
        List<List<Line>> bundles = new ArrayList<>();
        List<List<Line>> kits = new ArrayList<>();
        for (Line line : lines) {
            Item item = items.get(line.index());
            if (line.rejection() != null) {
                out[line.index()] = LineAvailabilityResponse.unavailable(line.index(), line.rejection());
            } else if (item.getBundleId() != null) {
                bundles.add(List.of(line));
            } else if (item.getKitId() != null) {
                kits.add(List.of(line));
            } else {
                products.computeIfAbsent(
                        new StockKey(line.cartLine().productId(), line.cartLine().variantId()),
                        key -> new ArrayList<>()).add(line);
            }
        }

        List<List<Line>> groups = new ArrayList<>(products.values());
        groups.addAll(bundles);
        groups.addAll(kits);
        Map<StockKey, Integer> left = new HashMap<>();
        for (List<Line> group : groups) {
            int quantity = group.stream().mapToInt(line -> line.cartLine().quantity()).sum();
            Line first = group.get(0);
            Integer possible = null;
            for (Map.Entry<StockKey, StockNeed> need : first.needs().entrySet()) {
                if (need.getValue().stock() == null) continue;
                int units = left.getOrDefault(need.getKey(), need.getValue().stock()) / need.getValue().perUnit();
                possible = possible == null ? units : Math.min(possible, units);
            }
            if (possible != null && possible >= quantity) {
                first.needs().forEach((key, need) -> {
                    if (need.stock() != null) {
                        left.put(key, left.getOrDefault(key, need.stock()) - quantity * need.perUnit());
                    }
                });
            }
            for (Line line : group) {
                out[line.index()] = stockAvailability(line.index(), quantity, possible, first.oversellAllowed())
                        .withPrice(line.cartLine().unitBasePrice(), items.get(line.index()).getExpectedUnitPrice());
            }
        }
        return List.of(out);
    }

    /**
     * Mirrors order creation: backorder always lets a sold-out line through, pre-order only when the
     * company has pre-orders switched on as well.
     */
    private static boolean oversellAllowed(boolean backorderEnabled, boolean preorderEnabled, Product product) {
        return backorderEnabled || (preorderEnabled && product.getCompany().isPreordersEnabled());
    }

    /** Null stock = untracked; {@code quantity} is the combined demand of identical lines. */
    static LineAvailabilityResponse stockAvailability(int index, int quantity, Integer stock, boolean oversellAllowed) {
        if (stock == null || oversellAllowed || stock >= quantity) {
            return LineAvailabilityResponse.ok(index);
        }
        return LineAvailabilityResponse.shortOfStock(index, Math.max(stock, 0));
    }

    private PricingQuoteResponse toResponse(PricingResult r, CheckoutTotals totals, RewardsResponse rewards, String currency,
                                            List<LineAvailabilityResponse> availability) {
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
                MoneyUtil.fromCents(totals.premiumDiscountCents()),
                rewards,
                totals.finalTotal(),
                currency,
                r.warnings(),
                availability);
    }
}
