package backend.services.impl.cart;

import backend.models.core.CartItem.KitSelection;
import backend.models.core.OrderItem;
import backend.utilities.TokenHashing;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/** Identity of a cart line. Hashed because a kit with many slots would not fit in an index. */
final class CartLineKeys {

    private CartLineKeys() {}

    static String product(UUID productId, UUID variantId) {
        return TokenHashing.sha256("p:" + productId + ":" + variantId);
    }

    /** The order of the selections does not matter. */
    static String kit(UUID kitId, List<KitSelection> selections) {
        return TokenHashing.sha256("k:" + kitId + ":" + selections.stream()
                .sorted(Comparator.comparing(KitSelection::slotId))
                .map(s -> s.slotId() + "=" + s.productId() + "/" + s.variantId() + "x" + s.quantity())
                .collect(Collectors.joining(",")));
    }

    /** Null for lines a cart cannot hold. */
    static String of(OrderItem item) {
        if (item.getProduct() != null) {
            return product(item.getProduct().getId(), item.getVariant() != null ? item.getVariant().getId() : null);
        }
        if (item.getKit() == null || item.getKitSelections().stream()
                .anyMatch(s -> s.getSlot() == null || s.getProduct() == null)) {
            return null;
        }
        return kit(item.getKit().getId(), item.getKitSelections().stream()
                .map(s -> new KitSelection(s.getSlot().getId(), s.getProduct().getId(),
                        s.getVariant() != null ? s.getVariant().getId() : null, s.getQuantity()))
                .toList());
    }
}
