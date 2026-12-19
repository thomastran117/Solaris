package backend.dtos.requests.checkout;

import backend.dtos.requests.order.CreateOrderRequest.OrderItemRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/** The cart and delivery address to price shipping for. Field names match {@code POST /orders}. */
@Getter
@Setter
@NoArgsConstructor
public class CheckoutShippingRequest {

    @NotEmpty(message = "items must contain at least one line")
    @Size(max = 200, message = "items must contain at most 200 lines")
    @Valid
    private List<@NotNull OrderItemRequest> items;

    @Size(min = 3, max = 3, message = "Currency must be a 3-letter ISO code")
    private String currency = "USD";

    @NotBlank
    @Size(max = 255)
    private String shipStreet;

    @Size(max = 255)
    private String shipStreet2;

    @NotBlank
    @Size(max = 100)
    private String shipCity;

    @Size(max = 100)
    private String shipState;

    @NotBlank
    @Size(max = 20)
    private String shipPostalCode;

    @NotNull
    @Pattern(regexp = "^[A-Z]{2}$", message = "country must be a 2-letter ISO 3166-1 alpha-2 code")
    private String shipCountry;
}
