package backend.dtos.requests.cart;

import backend.dtos.requests.order.CreateOrderRequest.KitSelectionRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** A cart line, identified by what it contains: a product (and variant) or a configured kit. */
@Getter
@Setter
@NoArgsConstructor
public class CartItemRequest {

    private UUID productId;

    private UUID variantId;

    private UUID kitId;

    @Valid
    @Size(max = 100, message = "kitSelections must contain at most 100 entries")
    private List<KitSelectionRequest> kitSelections;

    /** The quantity the line should have, not an amount to add. */
    @Min(value = 1, message = "quantity must be >= 1")
    @Max(value = 999, message = "quantity must be <= 999")
    private int quantity;

    /**
     * Price the buyer saw and accepted. Only used to report a later change. When omitted, an
     * existing line keeps its price and a new one gets the current price.
     */
    @DecimalMin(value = "0", message = "unitPrice cannot be negative")
    @Digits(integer = 10, fraction = 2)
    private BigDecimal unitPrice;

    @AssertTrue(message = "exactly one of productId or kitId must be provided")
    public boolean isLineTypeValid() {
        return (productId != null) != (kitId != null);
    }
}
