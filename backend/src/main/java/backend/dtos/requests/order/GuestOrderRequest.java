package backend.dtos.requests.order;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record GuestOrderRequest(
        @NotBlank @Email @Size(max = 255) String contactEmail,
        @NotBlank String captcha,
        @NotNull @Valid CreateOrderRequest order) {}
