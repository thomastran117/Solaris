package backend.dtos.requests.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * A one-time token sent in the request body (email or device verification), so it stays out
 * of URLs and request logs. The verify endpoints still accept {@code ?token=} for links that
 * were emailed before the body form existed.
 */
public record TokenRequest(
        @NotBlank(message = "token is required")
        @Size(max = 256, message = "token is too long")
        String token
) {}
