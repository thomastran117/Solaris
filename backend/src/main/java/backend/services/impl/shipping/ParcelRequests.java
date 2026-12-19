package backend.services.impl.shipping;

import backend.dtos.shipping.ShippingRateRequest;
import backend.models.core.InventoryLocation;
import backend.models.core.Product;

import java.util.List;

/** Describes a group of items as one parcel: summed weight, largest footprint, stacked height. */
public final class ParcelRequests {

    /** Used when a product has no shipping dimensions set. */
    private static final int DEFAULT_DIM_CM = 10;

    private ParcelRequests() {}

    /** @param product null for bundles and kits, which use the defaults */
    public record Line(Product product, int quantity) {}

    public record Address(String street, String street2, String city, String state, String postalCode, String country) {}

    public static ShippingRateRequest of(InventoryLocation origin, Address to, List<Line> lines,
                                         int defaultWeightGrams, String currency) {
        int weightGrams = 0;
        int lengthCm = 0;
        int widthCm = 0;
        int heightCm = 0;
        for (Line line : lines) {
            Product product = line.product();
            int quantity = Math.max(1, line.quantity());
            // 0 means the vendor did not fill the field in.
            weightGrams += orDefault(product != null ? product.getWeightGrams() : 0, defaultWeightGrams) * quantity;
            lengthCm = Math.max(lengthCm, orDefault(product != null ? product.getLengthCm() : 0, DEFAULT_DIM_CM));
            widthCm = Math.max(widthCm, orDefault(product != null ? product.getWidthCm() : 0, DEFAULT_DIM_CM));
            heightCm += orDefault(product != null ? product.getHeightCm() : 0, DEFAULT_DIM_CM) * quantity;
        }
        return new ShippingRateRequest(
                origin != null ? origin.getAddress() : null,
                origin != null ? origin.getCity() : null,
                origin != null ? origin.getStateProvince() : null,
                origin != null ? origin.getPostalCode() : null,
                origin != null ? origin.getCountry() : null,
                to.street(), to.street2(), to.city(), to.state(), to.postalCode(), to.country(),
                weightGrams, lengthCm, widthCm, heightCm, currency);
    }

    private static int orDefault(int value, int fallback) {
        return value > 0 ? value : fallback;
    }
}
