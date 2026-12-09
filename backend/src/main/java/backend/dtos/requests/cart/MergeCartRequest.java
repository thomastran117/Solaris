package backend.dtos.requests.cart;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/** The cart a buyer filled before signing in. */
@Getter
@Setter
@NoArgsConstructor
public class MergeCartRequest {

    @NotNull(message = "items is required")
    @Size(max = 100, message = "items must contain at most 100 lines")
    @Valid
    private List<@NotNull CartItemRequest> items;
}
