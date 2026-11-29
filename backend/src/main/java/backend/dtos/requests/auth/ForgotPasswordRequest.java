package backend.dtos.requests.auth;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotEmpty;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.Setter;

/**
 * Body of {@code POST /auth/password/forgot} and {@code POST /auth/verify/resend}: an email
 * address plus a captcha token. Both endpoints answer 202 whether or not the account exists.
 */
@Getter
@Setter
@AllArgsConstructor
public class ForgotPasswordRequest {
    @Email(message = "Invalid email format")
    @NotEmpty(message = "Email cannot be empty")
    private String email;

    @NotEmpty(message = "Captcha cannot be empty")
    private String captcha;
}
