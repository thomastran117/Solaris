package backend.dtos.requests.auth;

import backend.annotations.strongPassword.StrongPassword;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

/** Body of {@code POST /auth/password/change} (signed in). */
public record ChangePasswordRequest(
        @NotEmpty(message = "Current password cannot be empty")
        @Size(max = 256, message = "Current password is too long")
        String currentPassword,

        @StrongPassword(minLength = 8)
        String newPassword
) {}
