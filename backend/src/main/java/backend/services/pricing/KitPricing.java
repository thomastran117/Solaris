package backend.services.pricing;

import backend.dtos.requests.order.CreateOrderRequest.KitSelectionRequest;
import backend.exceptions.http.BadRequestException;
import backend.models.core.KitSlot;
import backend.models.core.KitSlotChoice;
import backend.models.core.Product;
import backend.models.core.ProductKit;
import backend.models.core.ProductVariant;
import backend.models.enums.ProductStatus;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * A buyer's kit selections, checked against the kit and priced. Shared by the quote and order
 * creation. Stock is not checked here.
 *
 * @param unitPrice price of one kit: each component's price plus its choice's price difference
 */
public record KitPricing(List<Component> components, BigDecimal unitPrice) {

    /** @param quantity units of the component in one kit */
    public record Component(KitSlot slot, Product product, ProductVariant variant, int quantity, BigDecimal unitPrice) {}

    /** @throws BadRequestException when the selections do not make a kit that can be bought */
    public static KitPricing resolve(ProductKit kit, List<KitSelectionRequest> selections) {
        Map<UUID, KitSlot> slots = new HashMap<>();
        kit.getSlots().forEach(slot -> slots.put(slot.getId(), slot));
        requireValidSlots(kit, slots, selections);

        List<Component> components = new ArrayList<>();
        BigDecimal unitPrice = BigDecimal.ZERO;
        for (KitSelectionRequest selection : selections) {
            KitSlot slot = slots.get(selection.getSlotId());
            KitSlotChoice choice = slot.getChoices().stream()
                    .filter(c -> c.getProduct().getId().equals(selection.getProductId())
                            && Objects.equals(c.getVariant() != null ? c.getVariant().getId() : null,
                                    selection.getVariantId()))
                    .findFirst()
                    .orElseThrow(() -> new BadRequestException("Invalid choice for slot '" + slot.getName() + "'"));
            Product product = choice.getProduct();
            ProductVariant variant = choice.getVariant();

            // A misconfigured kit must not let an order reference another company's product, or add
            // up prices in different currencies.
            if (!product.getCompany().getId().equals(kit.getCompany().getId())) {
                throw new BadRequestException("Kit configuration error: product '" + product.getName()
                        + "' does not belong to the kit's company");
            }
            if (!kit.getCurrency().equalsIgnoreCase(product.getCurrency())) {
                throw new BadRequestException("Kit configuration error: product '" + product.getName()
                        + "' is not priced in the kit's currency");
            }
            if (product.getStatus() != ProductStatus.ACTIVE || !product.isPurchasable()) {
                throw new BadRequestException("Kit '" + kit.getName() + "' — product '" + product.getName()
                        + "' is not available");
            }
            if (variant != null && !variant.isPurchasable()) {
                throw new BadRequestException("Kit '" + kit.getName() + "' — selected variant of '"
                        + product.getName() + "' is not available");
            }

            BigDecimal base = variant != null ? variant.getPrice() : product.getPrice();
            BigDecimal price = choice.getPriceDelta() != null ? base.add(choice.getPriceDelta()) : base;
            components.add(new Component(slot, product, variant, selection.getQuantity(), price));
            unitPrice = unitPrice.add(price.multiply(BigDecimal.valueOf(selection.getQuantity())));
        }
        return new KitPricing(components, unitPrice);
    }

    private static void requireValidSlots(ProductKit kit, Map<UUID, KitSlot> slots, List<KitSelectionRequest> selections) {
        Map<UUID, KitSelectionRequest> bySlot = new HashMap<>();
        for (KitSelectionRequest selection : selections) {
            if (!slots.containsKey(selection.getSlotId())) {
                throw new BadRequestException("Unrecognised slot id in kit '" + kit.getName() + "': "
                        + selection.getSlotId());
            }
            if (bySlot.put(selection.getSlotId(), selection) != null) {
                throw new BadRequestException("Duplicate slot selection for slot id: " + selection.getSlotId());
            }
        }
        for (KitSlot slot : kit.getSlots()) {
            KitSelectionRequest selection = bySlot.get(slot.getId());
            if (selection == null) {
                if (slot.isRequired()) {
                    throw new BadRequestException("Kit '" + kit.getName()
                            + "' requires a selection for slot '" + slot.getName() + "'");
                }
                continue;
            }
            if (selection.getQuantity() < slot.getMinQty() || selection.getQuantity() > slot.getMaxQty()) {
                throw new BadRequestException("Slot '" + slot.getName() + "' quantity must be between "
                        + slot.getMinQty() + " and " + slot.getMaxQty());
            }
        }
    }
}
