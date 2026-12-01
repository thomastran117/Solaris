package backend.services.impl.auth;

import backend.exceptions.http.OAuthNonceInvalidException;
import backend.exceptions.http.UnauthorizedException;
import backend.http.ClientInfo;
import backend.http.ClientRequestContext;
import backend.models.core.User;
import backend.models.other.OAuthUser;
import backend.services.intf.AuthAuditLogger;
import backend.services.intf.auth.AuthService;
import backend.services.intf.auth.DeviceService;
import backend.services.intf.auth.EmailVerificationService;
import backend.services.intf.auth.OAuthNonceService;
import backend.services.intf.auth.OAuthService;
import backend.services.intf.auth.TokenService;
import backend.services.intf.auth.UserService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class AuthServiceImpl implements AuthService {

    private final UserService userService;
    private final TokenService tokenService;
    private final OAuthService oauthService;
    private final OAuthNonceService nonceService;
    private final EmailVerificationService emailVerificationService;
    private final DeviceService deviceService;
    private final AuthAuditLogger audit;
    private final boolean deviceCheckEnabled;

    public AuthServiceImpl(UserService userService,
                           OAuthService oauthService,
                           OAuthNonceService nonceService,
                           TokenService tokenService,
                           EmailVerificationService emailVerificationService,
                           DeviceService deviceService,
                           AuthAuditLogger audit,
                           @Value("${app.security.device-check.enabled:true}") boolean deviceCheckEnabled) {
        this.userService = userService;
        this.tokenService = tokenService;
        this.oauthService = oauthService;
        this.nonceService = nonceService;
        this.emailVerificationService = emailVerificationService;
        this.deviceService = deviceService;
        this.audit = audit;
        this.deviceCheckEnabled = deviceCheckEnabled;
    }

    @Override
    public LoginAttemptResult localAuthenicate(String email, String password) {
        User user = userService.login(email, password);
        return handleDeviceCheck(user);
    }

    @Override
    public RefreshResult refresh(String refreshToken) {
        // consumeRefreshToken performs a single atomic GETDEL: exactly one concurrent
        // caller receives VALID; every other caller is rejected.
        TokenService.ConsumeResult consumed = tokenService.consumeRefreshToken(refreshToken);
        if (consumed.status() == TokenService.ConsumeStatus.REUSED) {
            TokenService.RefreshTokenPayload p = consumed.payload();
            audit.log(AuthAuditLogger.Event.REFRESH_REUSE_DETECTED,
                    p != null ? p.userId().toString() : null, "session revoked");
            throw new UnauthorizedException("Invalid or expired refresh token");
        }
        if (consumed.status() != TokenService.ConsumeStatus.VALID) {
            throw new UnauthorizedException("Invalid or expired refresh token");
        }
        TokenService.RefreshTokenPayload payload = consumed.payload();

        User user;
        try {
            user = userService.getAccessibleUserByID(payload.userId());
        } catch (RuntimeException e) {
            // Suspended/deleted since sign-in: end the session rather than leave it dormant.
            tokenService.revokeSession(payload.sid());
            throw e;
        }

        String role = user.getRole().toString();
        String newRefreshToken = tokenService.continueSession(payload.sid(), role, user.getEmail());
        if (newRefreshToken == null) {
            throw new UnauthorizedException("Invalid or expired refresh token");
        }
        String newAccessToken = tokenService.generateAccessToken(user.getId(), role, user.getEmail(), payload.sid());
        long expiresIn = tokenService.getAccessTokenExpiresInSeconds();

        return new RefreshResult(newAccessToken, newRefreshToken, expiresIn,
                user.getEmail(), role, user.getTier().name());
    }

    @Override
    public LoginAttemptResult googleAuthenicate(String token) {
        OAuthUser oauthUser = requireNonce(oauthService.verifyGoogleToken(token), "google");
        User user = userService.loginOrSignupGoogle(oauthUser);
        return handleDeviceCheck(user);
    }

    @Override
    public LoginAttemptResult microsoftAuthenticate(String token) {
        OAuthUser oauthUser = requireNonce(oauthService.verifyMicrosoftToken(token), "microsoft");
        User user = userService.loginOrSignupMicrosoft(oauthUser);
        return handleDeviceCheck(user);
    }

    @Override
    public LoginAttemptResult appleAuthenticate(String token) {
        OAuthUser oauthUser = requireNonce(oauthService.verifyAppleToken(token), "apple");
        User user = userService.loginOrSignupApple(oauthUser);
        return handleDeviceCheck(user);
    }

    @Override
    public SignupResult signup(String email, String password) {
        User user = userService.signup(email, password);
        emailVerificationService.initiateVerification(user.getId(), user.getEmail());
        return new SignupResult(user.getEmail(),
                "Account created. Please check your email to verify your account.");
    }

    @Override
    public void verifyEmail(String token) {
        UUID userId = emailVerificationService.consumeVerificationToken(token);
        userService.activateUser(userId);
    }

    @Override
    public LoginResult verifyDevice(String token) {
        DeviceService.DeviceVerificationPayload payload = deviceService.consumeDeviceVerificationToken(token);
        ClientInfo reconstructed = new ClientInfo(
                payload.ip(),
                payload.deviceType(),
                payload.browser(),
                payload.os(),
                payload.userAgent()
        );
        deviceService.recordDeviceSeen(payload.userId(), reconstructed);
        User user = userService.getAccessibleUserByID(payload.userId());
        return buildLoginResult(user, reconstructed);
    }

    @Override
    public void revokeRefreshToken(String refreshToken) {
        tokenService.revokeRefreshToken(refreshToken);
    }

    @Override
    public void revokeAllRefreshTokensForUser(UUID userId) {
        tokenService.revokeAllRefreshTokensForUser(userId);
    }

    // ---- private helpers ----

    /**
     * Binds the ID token to a sign-in this server started. Runs after the (retried) provider
     * verification so a transient provider failure never burns the nonce.
     */
    private OAuthUser requireNonce(OAuthUser oauthUser, String provider) {
        if (!nonceService.consume(provider, oauthUser.nonce())) {
            audit.log(AuthAuditLogger.Event.OAUTH_NONCE_REJECTED, oauthUser.email(), provider);
            throw new OAuthNonceInvalidException();
        }
        return oauthUser;
    }

    private LoginAttemptResult handleDeviceCheck(User user) {
        ClientInfo clientInfo = ClientRequestContext.get();
        if (!deviceCheckEnabled) {
            return LoginAttemptResult.success(buildLoginResult(user, clientInfo));
        }
        String fingerprint = deviceService.computeFingerprint(clientInfo.userAgent());
        if (deviceService.isKnownDevice(user.getId(), fingerprint)) {
            deviceService.recordDeviceSeen(user.getId(), clientInfo);
            return LoginAttemptResult.success(buildLoginResult(user, clientInfo));
        } else {
            deviceService.initiateDeviceVerification(user.getId(), user.getEmail(), clientInfo);
            return LoginAttemptResult.pendingVerification();
        }
    }

    private LoginResult buildLoginResult(User user, ClientInfo client) {
        TokenService.SessionClient sessionClient = client == null
                ? TokenService.SessionClient.UNKNOWN
                : new TokenService.SessionClient(
                        deviceService.computeFingerprint(client.userAgent()),
                        client.userAgent(),
                        client.ip());
        TokenService.IssuedSession session = tokenService.startSession(
                user.getId(), user.getRole().toString(), user.getEmail(), sessionClient);
        return new LoginResult(
                session.accessToken(),
                session.refreshToken(),
                user.getEmail(),
                user.getRole().toString(),
                user.getId(),
                user.getTier().name()
        );
    }
}
