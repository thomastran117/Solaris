package backend.exceptions.http;

/** 409 {@code SHIPPING_RATE_EXPIRED}: the order needs shipping prices fetched for this cart and address. */
public class ShippingRateExpiredException extends ConflictException {
    public ShippingRateExpiredException() {
        super("Shipping options need to be refreshed for this order");
    }
}
