package backend.dtos.requests.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Body of {@code POST /auth/google|microsoft|apple}. The ID token must carry the nonce issued
 * by {@code POST /auth/oauth/nonce}.
 */
public record OAuthLoginRequest(
        @NotBlank(message = "idToken is required")
        @Size(max = 16_384, message = "idToken is too long")
        String idToken
) {}
