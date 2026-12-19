package backend.dtos.responses.checkout;

import backend.dtos.shipping.ShippingRate;

import java.time.Instant;
import java.util.List;

/**
 * @param shippingRequired false when nothing in the cart is shipped (gift cards only); the order then
 *                         needs no rate and the other fields are empty
 * @param shippingQuoteId  send it with the chosen rate to {@code POST /orders}
 * @param expiresAt        until when these prices are honoured
 */
public record CheckoutShippingResponse(
        boolean shippingRequired,
        String shippingQuoteId,
        Instant expiresAt,
        List<ShippingRate> rates) {}
