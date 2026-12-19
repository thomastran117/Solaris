package backend.dtos.requests.pricing;

import backend.annotations.safeIdentifier.SafeIdentifier;
import backend.dtos.requests.order.CreateOrderRequest.KitSelectionRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Stateless quote request. Server-authoritative pricing: the caller sends only
 * (productId, variantId?, quantity) per product line, (bundleId, quantity) per bundle line or
 * (kitId, kitSelections, quantity) per kit line.
 */
@Getter
@Setter
@NoArgsConstructor
public class PricingQuoteRequest {

    @NotEmpty(message = "items must contain at least one line")
    @Size(max = 200, message = "items must contain at most 200 lines")
    @Valid
    private List<Item> items;

    @SafeIdentifier
    @Size(max = 100)
    private String couponCode;

    @Pattern(regexp = "^[A-Z]{3}$", message = "currency must be a 3-letter ISO 4217 code")
    private String currency;

    /** Points to use, limited to what fits. Ignored without a signed-in buyer. */
    @Min(value = 0, message = "loyaltyPointsToRedeem cannot be negative")
    private Integer loyaltyPointsToRedeem;

    /** Pay with as much store credit as possible. Ignored without a signed-in buyer. */
    private Boolean useStoreCredit;

    @DecimalMin(value = "0", message = "shippingAmount cannot be negative")
    private BigDecimal shippingAmount;

    /** Set for pickup: tax is then computed for the store instead of the destination. */
    private UUID pickupLocationId;

    // Optional tax destination. When omitted, the quote returns zero tax (taxSource=NONE) — a preview
    // must not show an estimated tax. When supplied, tax is computed for that jurisdiction.
    @Size(max = 2, message = "destinationCountry must be a 2-letter ISO code")
    private String destinationCountry;

    @Size(max = 2, message = "destinationState must be a 2-letter code")
    private String destinationState;

    @Pattern(regexp = "^[A-Za-z0-9 \\-]*$", message = "destinationPostalCode is not a valid postal code")
    @Size(max = 20)
    private String destinationPostalCode;

    @Getter
    @Setter
    @NoArgsConstructor
    public static class Item {
        /** Set for product lines only. */
        private UUID productId;

        /** Optional — when set, overrides product-level price. Only valid when productId is set. */
        private UUID variantId;

        /** Set for bundle lines only. */
        private UUID bundleId;

        /** Set for kit lines only. */
        private UUID kitId;

        /** The buyer's choice per kit slot. Only used when kitId is set. */
        @Valid
        @Size(max = 100, message = "kitSelections must contain at most 100 entries")
        private List<KitSelectionRequest> kitSelections;

        /** Unit price the buyer last saw. Only used to report a change, never to price the line. */
        private BigDecimal expectedUnitPrice;

        @Min(value = 1, message = "quantity must be >= 1")
        @Max(value = 999, message = "quantity must be <= 999")
        private int quantity;

        @AssertTrue(message = "exactly one of productId, bundleId or kitId must be provided")
        public boolean isLineTypeValid() {
            return Stream.of(productId != null, bundleId != null, kitId != null).filter(set -> set).count() == 1;
        }
    }
}
