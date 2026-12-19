package backend.dtos.responses.cart;

import backend.models.core.CartItem.KitSelection;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * @param items        oldest first
 * @param skippedItems lines of a merge that were left out because they can no longer be bought or
 *                     the cart is full; 0 for every other call
 */
public record CartResponse(List<Item> items, int skippedItems) {

    /**
     * @param unitPrice price the buyer last accepted; send it to the quote as expectedUnitPrice
     * @param detail    variant title, or the chosen kit components
     */
    public record Item(
            UUID id,
            UUID productId,
            UUID variantId,
            UUID kitId,
            List<KitSelection> kitSelections,
            int quantity,
            BigDecimal unitPrice,
            String currency,
            UUID companyId,
            String name,
            String detail,
            String thumbnailUrl) {}
}
