package backend.dtos.requests.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** Body of {@code POST /auth/oauth/nonce}. */
public record OAuthNonceRequest(
        @NotBlank(message = "provider is required")
        @Pattern(regexp = "google|microsoft|apple", message = "provider must be google, microsoft or apple")
        String provider
) {}
