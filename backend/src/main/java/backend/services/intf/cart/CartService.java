package backend.services.intf.cart;

import backend.dtos.requests.cart.CartItemRequest;
import backend.dtos.requests.cart.MergeCartRequest;
import backend.dtos.responses.cart.CartResponse;
import backend.models.core.OrderItem;

import java.util.Collection;
import java.util.UUID;

public interface CartService {

    CartResponse getCart(UUID userId);

    /** Adds the line, or sets its quantity when the cart already has it. The last write wins. */
    CartResponse putItem(UUID userId, CartItemRequest request);

    CartResponse removeItem(UUID userId, UUID itemId);

    CartResponse clear(UUID userId);

    /**
     * Adds the lines of a guest cart. A line in both carts keeps the larger quantity, so sending
     * the same merge again changes nothing.
     */
    CartResponse merge(UUID userId, MergeCartRequest request);

    /** Removes the lines an order was just placed for, in the caller's transaction. */
    void removeOrdered(UUID userId, Collection<OrderItem> orderItems);
}
