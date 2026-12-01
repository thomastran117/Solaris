package backend.controllers.impl.auth;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import backend.configurations.environment.EnvironmentSetting;
import backend.http.ClientInfo;
import backend.http.ClientRequestContext;
import backend.services.intf.AuthAuditLogger;
import backend.services.intf.CaptchaService;
import backend.services.intf.RateLimitService;
import backend.services.intf.auth.AuthService;
import backend.services.intf.auth.AccountRecoveryService;
import backend.services.intf.auth.DeviceService;
import backend.services.intf.auth.UserService;
import backend.configurations.application.ClientRequestFilter;
import backend.services.intf.auth.OAuthNonceService;
import backend.utilities.intf.Logger;
import backend.dtos.requests.auth.ChangePasswordRequest;
import backend.dtos.requests.auth.ForgotPasswordRequest;
import backend.dtos.requests.auth.OAuthLoginRequest;
import backend.dtos.requests.auth.ResetPasswordRequest;
import backend.dtos.requests.auth.TokenRequest;
import backend.dtos.responses.auth.SessionResponse;
import backend.dtos.requests.auth.OAuthNonceRequest;
import backend.dtos.requests.auth.SignupRequest;
import backend.dtos.responses.auth.OAuthNonceResponse;
import backend.dtos.responses.auth.AuthResponse;
import backend.dtos.responses.auth.DeviceVerificationRequiredResponse;
import backend.dtos.responses.auth.TokenResponse;
import backend.dtos.responses.device.DeviceResponse;
import backend.dtos.responses.general.MessageResponse;
import backend.dtos.requests.auth.LoginRequest;
import backend.exceptions.http.AppHttpException;
import backend.exceptions.http.BadRequestException;
import backend.exceptions.http.InternalServerErrorException;
import backend.exceptions.http.ResourceNotFoundException;
import backend.exceptions.http.ServiceUnavaliableException;
import backend.exceptions.http.UnauthorizedException;
import backend.annotations.csrf.CsrfGuarded;
import backend.annotations.requireAuth.RequireAuth;
import backend.security.oauth.InvalidOAuthTokenException;
import backend.security.oauth.OAuthProviderNotConfiguredException;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@RestController
@RequestMapping("/auth")
public class AuthController {


    private final AuthService authService;
    private final DeviceService deviceService;
    private final Logger logger;
    private final EnvironmentSetting env;
    private final RateLimitService rateLimitService;
    private final AuthAuditLogger audit;
    private final CaptchaService captchaService;
    private final backend.services.intf.auth.TokenService tokenService;
    private final OAuthNonceService nonceService;
    private final AccountRecoveryService accountRecoveryService;
    private final UserService userService;

    public AuthController(AuthService authService,
                          DeviceService deviceService, Logger logger,
                          EnvironmentSetting env, RateLimitService rateLimitService,
                          AuthAuditLogger audit, CaptchaService captchaService,
                          backend.services.intf.auth.TokenService tokenService,
                          OAuthNonceService nonceService,
                          AccountRecoveryService accountRecoveryService,
                          UserService userService) {
        this.authService = authService;
        this.deviceService = deviceService;
        this.logger = logger;
        this.env = env;
        this.rateLimitService = rateLimitService;
        this.audit = audit;
        this.captchaService = captchaService;
        this.tokenService = tokenService;
        this.nonceService = nonceService;
        this.accountRecoveryService = accountRecoveryService;
        this.userService = userService;
    }

    private String clientIp() {
        ClientInfo info = ClientRequestContext.get();
        String ip = info != null ? info.ip() : null;
        return ip == null || ip.isBlank() ? "unknown" : ip;
    }

    private String emailKey(String email) {
        // Lower-case to avoid trivially bypassing the per-account bucket by varying case.
        return email == null ? "" : email.trim().toLowerCase();
    }

    /** The cookie lives exactly as long as the refresh token it carries. */
    private long refreshCookieMaxAge() {
        return env.getSecurity().getJwt().getRefreshTokenTtlSeconds();
    }

    /**
     * Path stays {@code /} because {@code proxy.ts} reads the cookie's presence on page
     * routes. No {@code __Host-} prefix: it requires {@code Secure}, which local HTTP
     * development turns off.
     */
    private ResponseCookie buildRefreshCookie(String value, long maxAgeSeconds) {
        EnvironmentSetting.Security.Cookie cfg = env.getSecurity().getCookie();
        return ResponseCookie.from("refreshToken", value == null ? "" : value)
                .httpOnly(true)
                .secure(cfg.isSecure())
                .sameSite(cfg.getSameSite())
                .path("/")
                .maxAge(maxAgeSeconds)
                .build();
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@Valid @RequestBody LoginRequest request, HttpServletResponse response) {
        EnvironmentSetting.Security.RateLimits rl = env.getSecurity().getRateLimits();
        rateLimitService.enforce("auth:login:ip", clientIp(), rl.getLoginPerIpLimit(), rl.getWindowSeconds());
        rateLimitService.enforce("auth:login:email", emailKey(request.getEmail()),
                rl.getLoginPerEmailLimit(), rl.getWindowSeconds());
        rateLimitService.enforceLoginLockout(emailKey(request.getEmail()));
        verifyCaptchaOrThrow(request.getCaptcha());
        try {
            AuthService.LoginAttemptResult attempt = authService.localAuthenicate(
                    request.getEmail(), request.getPassword());

            if (attempt.deviceVerificationRequired()) {
                rateLimitService.clearLoginFailures(emailKey(request.getEmail()));
                audit.log(AuthAuditLogger.Event.DEVICE_VERIFICATION_REQUIRED, emailKey(request.getEmail()), null);
                return ResponseEntity.ok(DeviceVerificationRequiredResponse.standard());
            }
            rateLimitService.clearLoginFailures(emailKey(request.getEmail()));
            audit.log(AuthAuditLogger.Event.LOGIN_SUCCESS, emailKey(request.getEmail()), null);
            return buildLoginResponse(attempt.loginResult(), response);
        } catch (UnauthorizedException e) {
            rateLimitService.recordLoginFailure(emailKey(request.getEmail()),
                    rl.getLockoutThreshold(), rl.getLockoutWindowSeconds(), rl.getLockoutDurationSeconds());
            audit.log(AuthAuditLogger.Event.LOGIN_FAILURE, emailKey(request.getEmail()), e.getClass().getSimpleName());
            throw e;
        } catch (AppHttpException e) {
            audit.log(AuthAuditLogger.Event.LOGIN_FAILURE, emailKey(request.getEmail()), e.getClass().getSimpleName());
            throw e;
        } catch (Exception e) {
            audit.log(AuthAuditLogger.Event.LOGIN_FAILURE, emailKey(request.getEmail()), "internal-error");
            throw new InternalServerErrorException();
        }
    }

    @PostMapping("/signup")
    public ResponseEntity<?> signup(@Valid @RequestBody SignupRequest request) {
        EnvironmentSetting.Security.RateLimits rl = env.getSecurity().getRateLimits();
        rateLimitService.enforce("auth:signup:ip", clientIp(), rl.getSignupPerIpLimit(), rl.getWindowSeconds());
        verifyCaptchaOrThrow(request.getCaptcha());
        try {
            AuthService.SignupResult result = authService.signup(
                    request.getEmail(),
                    request.getPassword()
            );
            audit.log(AuthAuditLogger.Event.SIGNUP, emailKey(request.getEmail()), null);
            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(new MessageResponse(result.message()));
        } catch (AppHttpException e) {
            throw e;
        } catch (Exception e) {
            throw new InternalServerErrorException();
        }
    }

    /**
     * Redeems an email-verification link. The token goes in the JSON body; {@code ?token=}
     * is still accepted for links sent before the body form existed.
     */
    @PostMapping("/verify")
    public ResponseEntity<?> verifyEmail(@RequestParam(name = "token", required = false) String token,
                                         @Valid @RequestBody(required = false) TokenRequest body) {
        EnvironmentSetting.Security.RateLimits rl = env.getSecurity().getRateLimits();
        rateLimitService.enforce("auth:verify:ip", clientIp(), rl.getVerifyPerIpLimit(), rl.getWindowSeconds());
        try {
            authService.verifyEmail(body != null ? body.token() : token);
            return ResponseEntity.ok(new MessageResponse("Email verified successfully."));
        } catch (AppHttpException e) {
            throw e;
        } catch (Exception e) {
            throw new InternalServerErrorException();
        }
    }

    /** Redeems a device-verification link and signs the device in. Token in the body or {@code ?token=}. */
    @PostMapping("/verify-device")
    public ResponseEntity<?> verifyDevice(@RequestParam(name = "token", required = false) String token,
                                          @Valid @RequestBody(required = false) TokenRequest body,
                                          HttpServletResponse response) {
        EnvironmentSetting.Security.RateLimits rl = env.getSecurity().getRateLimits();
        rateLimitService.enforce("auth:verify-device:ip", clientIp(), rl.getVerifyDevicePerIpLimit(), rl.getWindowSeconds());
        try {
            AuthService.LoginResult result = authService.verifyDevice(body != null ? body.token() : token);
            return buildLoginResponse(result, response);
        } catch (AppHttpException e) {
            throw e;
        } catch (Exception e) {
            throw new InternalServerErrorException();
        }
    }

    @RequireAuth
    @GetMapping("/devices")
    public ResponseEntity<?> listDevices() {
        try {
            UUID userId = resolveUserId();
            List<DeviceResponse> devices = deviceService.getDevicesForUser(userId).stream()
                    .map(d -> new DeviceResponse(
                            d.getId(),
                            d.getFingerprint(),
                            d.getDeviceType().name(),
                            d.getBrowser(),
                            d.getOs(),
                            d.getLastIp(),
                            d.getCreatedAt(),
                            d.getLastSeenAt()
                    ))
                    .collect(Collectors.toList());
            return ResponseEntity.ok(devices);
        } catch (AppHttpException e) {
            throw e;
        } catch (Exception e) {
            throw new InternalServerErrorException();
        }
    }

    @RequireAuth
    @DeleteMapping("/devices/{id}")
    public ResponseEntity<?> removeDevice(@PathVariable UUID id) {
        try {
            UUID userId = resolveUserId();
            deviceService.removeDevice(userId, id);
            return ResponseEntity.noContent().build();
        } catch (AppHttpException e) {
            throw e;
        } catch (Exception e) {
            throw new InternalServerErrorException();
        }
    }

    @CsrfGuarded
    @PostMapping("/refresh")
    public ResponseEntity<TokenResponse> refreshToken(HttpServletRequest request, HttpServletResponse response) {
        EnvironmentSetting.Security.RateLimits rl = env.getSecurity().getRateLimits();
        rateLimitService.enforce("auth:refresh:ip", clientIp(), rl.getRefreshPerIpLimit(), rl.getWindowSeconds());
        String refreshToken = null;
        if (request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if ("refreshToken".equals(cookie.getName())) {
                    refreshToken = cookie.getValue();
                    break;
                }
            }
        }

        AuthService.RefreshResult result = authService.refresh(refreshToken);

        ResponseCookie cookie = buildRefreshCookie(result.refreshToken(), refreshCookieMaxAge());
        response.addHeader("Set-Cookie", cookie.toString());

        audit.log(AuthAuditLogger.Event.REFRESH, null, null);
        return ResponseEntity.ok(new TokenResponse(
                result.accessToken(),
                "Bearer",
                result.expiresInSeconds(),
                result.email(),
                result.role(),
                result.tier()
        ));
    }

    @CsrfGuarded
    @PostMapping("/logout")
    public ResponseEntity<?> logout(HttpServletRequest request, HttpServletResponse response) {
        // Blacklist the current access token so it cannot be re-used within its remaining TTL.
        String authHeader = request.getHeader("Authorization");
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            tokenService.blacklistAccessToken(authHeader.substring(7));
        }

        String refreshToken = null;
        if (request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if ("refreshToken".equals(cookie.getName())) {
                    refreshToken = cookie.getValue();
                    break;
                }
            }
        }
        if (refreshToken != null) {
            authService.revokeRefreshToken(refreshToken);
        }
        ResponseCookie clearCookie = buildRefreshCookie("", 0);
        response.addHeader("Set-Cookie", clearCookie.toString());
        audit.log(AuthAuditLogger.Event.LOGOUT, null, null);
        return ResponseEntity.ok(new MessageResponse("Logged out."));
    }

    /**
     * Issues a single-use nonce for a provider sign-in. The browser passes it to the
     * provider's authorize request; the resulting ID token must carry it.
     */
    @PostMapping("/oauth/nonce")
    public ResponseEntity<OAuthNonceResponse> oauthNonce(@Valid @RequestBody OAuthNonceRequest request) {
        EnvironmentSetting.Security.RateLimits rl = env.getSecurity().getRateLimits();
        rateLimitService.enforce("auth:oauth-nonce:ip", clientIp(), rl.getOauthPerIpLimit(), rl.getWindowSeconds());
        OAuthNonceService.IssuedNonce issued = nonceService.issue(request.provider());
        return ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .body(new OAuthNonceResponse(issued.nonce(), issued.expiresInSeconds()));
    }

    @PostMapping("/google")
    public ResponseEntity<?> googleLogin(@Valid @RequestBody OAuthLoginRequest body, HttpServletResponse response) {
        return oauthLogin("Google", () -> authService.googleAuthenicate(body.idToken()), response);
    }

    @PostMapping("/apple")
    public ResponseEntity<?> appleLogin(@Valid @RequestBody OAuthLoginRequest body, HttpServletResponse response) {
        return oauthLogin("Apple", () -> authService.appleAuthenticate(body.idToken()), response);
    }

    @PostMapping("/microsoft")
    public ResponseEntity<?> microsoftLogin(@Valid @RequestBody OAuthLoginRequest body, HttpServletResponse response) {
        return oauthLogin("Microsoft", () -> authService.microsoftAuthenticate(body.idToken()), response);
    }

    private ResponseEntity<?> oauthLogin(String providerLabel,
                                         Supplier<AuthService.LoginAttemptResult> signIn,
                                         HttpServletResponse response) {
        EnvironmentSetting.Security.RateLimits rl = env.getSecurity().getRateLimits();
        rateLimitService.enforce("auth:oauth:ip", clientIp(), rl.getOauthPerIpLimit(), rl.getWindowSeconds());
        try {
            AuthService.LoginAttemptResult attempt = signIn.get();

            if (attempt.deviceVerificationRequired()) {
                return ResponseEntity.ok(DeviceVerificationRequiredResponse.standard());
            }
            return buildLoginResponse(attempt.loginResult(), response);
        } catch (OAuthProviderNotConfiguredException e) {
            throw new ServiceUnavaliableException(providerLabel + " sign-in is not available on this server");
        } catch (InvalidOAuthTokenException e) {
            throw new UnauthorizedException("Invalid or expired " + providerLabel + " token");
        } catch (AppHttpException e) {
            throw e;
        } catch (Exception e) {
            throw new InternalServerErrorException();
        }
    }

    // ─── Account recovery ────────────────────────────────────────────────────

    /** Resends the verification email. Always 202, so it reveals nothing about the email. */
    @PostMapping("/verify/resend")
    public ResponseEntity<MessageResponse> resendVerification(@Valid @RequestBody ForgotPasswordRequest request) {
        enforceRecoveryLimits("auth:verify-resend", request.getEmail());
        verifyCaptchaOrThrow(request.getCaptcha());
        accountRecoveryService.resendVerification(request.getEmail());
        return ResponseEntity.accepted().body(new MessageResponse(
                "If that account is waiting for verification, we've sent a new link."));
    }

    /** Emails a password reset link. Always 202, so it reveals nothing about the email. */
    @PostMapping("/password/forgot")
    public ResponseEntity<MessageResponse> forgotPassword(@Valid @RequestBody ForgotPasswordRequest request) {
        enforceRecoveryLimits("auth:password-forgot", request.getEmail());
        verifyCaptchaOrThrow(request.getCaptcha());
        accountRecoveryService.requestPasswordReset(request.getEmail());
        return ResponseEntity.accepted().body(new MessageResponse(
                "If an account uses that email, we've sent a link to reset the password."));
    }

    /** Sets a new password from a reset link and signs out every session. */
    @PostMapping("/password/reset")
    public ResponseEntity<MessageResponse> resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
        EnvironmentSetting.Security.RateLimits rl = env.getSecurity().getRateLimits();
        rateLimitService.enforce("auth:password-reset:ip", clientIp(), rl.getPasswordChangePerLimit(), rl.getWindowSeconds());
        accountRecoveryService.resetPassword(request.getToken(), request.getPassword());
        return ResponseEntity.ok(new MessageResponse("Password updated. Sign in with your new password."));
    }

    /** Changes the password of the signed-in user; other sessions are signed out. */
    @RequireAuth
    @PostMapping("/password/change")
    public ResponseEntity<MessageResponse> changePassword(@Valid @RequestBody ChangePasswordRequest request,
                                                          HttpServletRequest httpRequest) {
        UUID userId = resolveUserId();
        EnvironmentSetting.Security.RateLimits rl = env.getSecurity().getRateLimits();
        rateLimitService.enforce("auth:password-change:user", userId.toString(), rl.getPasswordChangePerLimit(), rl.getWindowSeconds());
        userService.changePassword(userId, request.currentPassword(), request.newPassword(), currentSessionId(httpRequest));
        return ResponseEntity.ok(new MessageResponse("Password changed. Other devices have been signed out."));
    }

    // ─── Sessions ────────────────────────────────────────────────────────────

    /** The caller's signed-in sessions, most recently used first; the current one is flagged. */
    @RequireAuth
    @GetMapping("/sessions")
    public ResponseEntity<List<SessionResponse>> listSessions(HttpServletRequest httpRequest) {
        UUID userId = resolveUserId();
        String current = currentSessionId(httpRequest);
        List<SessionResponse> sessions = tokenService.listSessions(userId).stream()
                .map(s -> {
                    String ua = s.userAgent() == null ? "" : s.userAgent();
                    return new SessionResponse(
                            s.sid(),
                            ClientRequestFilter.resolveBrowser(ua),
                            ClientRequestFilter.resolveOs(ua),
                            ClientRequestFilter.resolveDeviceType(ua).name(),
                            s.ip(),
                            s.createdAt(),
                            s.lastUsedAt(),
                            s.sid().equals(current));
                })
                .collect(Collectors.toList());
        return ResponseEntity.ok(sessions);
    }

    /** Signs out one of the caller's sessions. Another user's or an unknown id is 404. */
    @RequireAuth
    @DeleteMapping("/sessions/{sessionId}")
    public ResponseEntity<Void> revokeSession(@PathVariable String sessionId) {
        UUID userId = resolveUserId();
        if (!tokenService.revokeSessionOwnedBy(userId, sessionId)) {
            throw new ResourceNotFoundException("Session not found.");
        }
        audit.log(AuthAuditLogger.Event.SESSION_REVOKED, userId.toString(), null);
        return ResponseEntity.noContent().build();
    }

    /** Signs out every session of the caller except the one making this request. */
    @RequireAuth
    @PostMapping("/sessions/revoke-others")
    public ResponseEntity<MessageResponse> revokeOtherSessions(HttpServletRequest httpRequest) {
        UUID userId = resolveUserId();
        String current = currentSessionId(httpRequest);
        if (current == null) {
            // A token without a session id cannot be told apart from the others; refuse
            // rather than sign the caller out too.
            throw new BadRequestException("Sign in again to manage your sessions.");
        }
        tokenService.revokeAllSessions(userId, current);
        audit.log(AuthAuditLogger.Event.SESSIONS_REVOKED, userId.toString(), "except current");
        return ResponseEntity.ok(new MessageResponse("Signed out of all other sessions."));
    }

    @RequireAuth
    @GetMapping("/hello")
    public String Hello() {
        return "hello authorized user!";
    }

    // ---- private helpers ----

    private void enforceRecoveryLimits(String scope, String email) {
        EnvironmentSetting.Security.RateLimits rl = env.getSecurity().getRateLimits();
        rateLimitService.enforce(scope + ":ip", clientIp(), rl.getAccountRecoveryPerIpLimit(), rl.getWindowSeconds());
        rateLimitService.enforce(scope + ":email", emailKey(email), rl.getAccountRecoveryPerEmailLimit(), rl.getWindowSeconds());
    }

    /** The {@code sid} of the access token on this request, or null. */
    private String currentSessionId(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) return null;
        return tokenService.sessionIdOf(header.substring(7));
    }

    private void verifyCaptchaOrThrow(String token) {
        if (!captchaService.verify(token, clientIp())) {
            throw new BadRequestException("Captcha verification failed.");
        }
    }

    private ResponseEntity<?> buildLoginResponse(AuthService.LoginResult result, HttpServletResponse response) {
        ResponseCookie cookie = buildRefreshCookie(result.refreshToken(), refreshCookieMaxAge());
        response.addHeader("Set-Cookie", cookie.toString());
        return ResponseEntity.ok(
                new AuthResponse(result.accessToken(), result.email(), result.usertype(), result.userId(), result.tier()));
    }

    private UUID resolveUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return (UUID) auth.getPrincipal();
    }
}
