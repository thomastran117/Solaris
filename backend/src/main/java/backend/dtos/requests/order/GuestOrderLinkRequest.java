package backend.dtos.requests.order;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record GuestOrderLinkRequest(
        @NotNull UUID orderId,
        @NotBlank @Email @Size(max = 255) String contactEmail,
        @NotBlank String captcha) {}
