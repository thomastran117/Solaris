package backend.services.intf.checkout;

import backend.dtos.requests.checkout.CheckoutShippingRequest;
import backend.dtos.requests.order.CreateOrderRequest;
import backend.dtos.responses.checkout.CheckoutShippingResponse;
import backend.dtos.shipping.ShippingRate;

public interface CheckoutShippingService {

    /** Prices shipping for a cart that has not been ordered yet, and remembers the prices for 30 minutes. */
    CheckoutShippingResponse quote(CheckoutShippingRequest request);

    /**
     * The rate the buyer chose, at the price they were shown.
     *
     * @throws backend.exceptions.http.ShippingRateExpiredException when the prices are missing, too
     *         old, or were fetched for another cart or address
     */
    ShippingRate requireRate(CreateOrderRequest request);
}
