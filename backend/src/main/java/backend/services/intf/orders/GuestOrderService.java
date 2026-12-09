package backend.services.intf.orders;

import backend.dtos.requests.order.CreateOrderRequest;
import backend.dtos.responses.order.GuestOrderResponse;

import java.util.Optional;
import java.util.UUID;

/** Orders without an account. Access is by a secret token per order (ADR 0002). */
public interface GuestOrderService {

    /** The order already created with this key, with a new access token. */
    Optional<GuestOrderResponse> findForKey(String contactEmail, CreateOrderRequest request, String idempotencyKey);

    GuestOrderResponse create(String contactEmail, CreateOrderRequest request, String idempotencyKey);

    /**
     * The guest user to act as for this order.
     *
     * @throws backend.exceptions.http.ResourceNotFoundException for a wrong or expired token, exactly
     *         as for an order that does not exist
     */
    UUID requireGuest(UUID orderId, String token);

    /** A new access token for the order. Return it to the buyer, never store it. */
    String issueToken(UUID orderId);

    /** Emails a new link if the address is the order's own. Gives no sign of whether it was. */
    void resendLink(UUID orderId, String contactEmail);
}
