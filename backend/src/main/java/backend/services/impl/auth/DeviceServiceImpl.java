package backend.services.impl.auth;

import backend.configurations.environment.EnvironmentSetting;
import backend.exceptions.http.BadRequestException;
import backend.exceptions.http.ResourceNotFoundException;
import backend.http.ClientInfo;
import backend.http.DeviceType;
import backend.models.core.UserDevice;
import backend.repositories.UserDeviceRepository;
import backend.repositories.UserRepository;
import backend.services.intf.CacheService;
import backend.exceptions.http.TokenInvalidException;
import backend.services.intf.auth.DeviceService;
import backend.services.intf.auth.OneTimeTokenService;
import backend.services.intf.auth.TokenService;
import backend.services.intf.support.EmailService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class DeviceServiceImpl implements DeviceService {

    /**
     * Raw-token keys written before tokens moved to {@link OneTimeTokenService}; redeemed as a
     * fallback until they expire (DEVICE_VERIFICATION_TTL_SECONDS, ten minutes by default).
     */
    static final String LEGACY_DEVICE_VERIFY_PREFIX = "device:verify:";

    private final UserDeviceRepository userDeviceRepository;
    private final UserRepository userRepository;
    private final CacheService cache;
    private final EmailService emailService;
    private final EnvironmentSetting env;
    private final OneTimeTokenService oneTimeTokens;
    private final TokenService tokenService;

    public DeviceServiceImpl(UserDeviceRepository userDeviceRepository,
                             UserRepository userRepository,
                             CacheService cache,
                             EmailService emailService,
                             EnvironmentSetting env,
                             OneTimeTokenService oneTimeTokens,
                             TokenService tokenService) {
        this.userDeviceRepository = userDeviceRepository;
        this.userRepository = userRepository;
        this.cache = cache;
        this.emailService = emailService;
        this.env = env;
        this.oneTimeTokens = oneTimeTokens;
        this.tokenService = tokenService;
    }

    @Override
    public String computeFingerprint(String userAgent) {
        String input = userAgent == null ? "" : userAgent;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    @Override
    public boolean isKnownDevice(UUID userId, String fingerprint) {
        return userDeviceRepository.findByUserIdAndFingerprint(userId, fingerprint).isPresent();
    }

    @Override
    @Transactional
    public void recordDeviceSeen(UUID userId, ClientInfo clientInfo) {
        String fingerprint = computeFingerprint(clientInfo.userAgent());
        Optional<UserDevice> existing = userDeviceRepository.findByUserIdAndFingerprint(userId, fingerprint);
        if (existing.isPresent()) {
            UserDevice device = existing.get();
            device.setLastSeenAt(Instant.now());
            device.setLastIp(clientInfo.ip());
            userDeviceRepository.save(device);
        } else {
            UserDevice device = new UserDevice();
            device.setUser(userRepository.getReferenceById(userId));
            device.setFingerprint(fingerprint);
            device.setDeviceType(clientInfo.deviceType());
            device.setBrowser(clientInfo.browser());
            device.setOs(clientInfo.os());
            device.setUserAgent(clientInfo.userAgent());
            device.setLastIp(clientInfo.ip());
            device.setLastSeenAt(Instant.now());
            userDeviceRepository.save(device);
        }
    }

    @Override
    public void initiateDeviceVerification(UUID userId, String email, ClientInfo clientInfo) {
        String fingerprint = computeFingerprint(clientInfo.userAgent());
        String payload = userId + "|" +
                fingerprint + "|" +
                clientInfo.browser() + "|" +
                clientInfo.os() + "|" +
                clientInfo.deviceType().name() + "|" +
                clientInfo.ip() + "|" +
                clientInfo.userAgent();

        long ttl = env.getEmail().getDeviceVerificationTokenTtlSeconds();
        String token = oneTimeTokens.issue(OneTimeTokenService.DEVICE_VERIFICATION, payload, ttl);
        emailService.sendDeviceVerificationEmail(email, token,
                clientInfo.browser(), clientInfo.os(), clientInfo.ip());
    }

    @Override
    public DeviceVerificationPayload consumeDeviceVerificationToken(String token) {
        if (token == null || token.isBlank()) {
            throw new TokenInvalidException();
        }
        String raw;
        try {
            raw = oneTimeTokens.consume(OneTimeTokenService.DEVICE_VERIFICATION, token);
        } catch (TokenInvalidException e) {
            raw = cache.getAndDelete(LEGACY_DEVICE_VERIFY_PREFIX + token);
            if (raw == null) throw e;
        }
        String[] parts = raw.split("\\|", 7);
        if (parts.length != 7) {
            throw new BadRequestException("Malformed device verification token.");
        }
        UUID userId;
        try {
            userId = UUID.fromString(parts[0]);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Malformed device verification token.");
        }
        DeviceType deviceType;
        try {
            deviceType = DeviceType.valueOf(parts[4]);
        } catch (IllegalArgumentException e) {
            deviceType = DeviceType.UNKNOWN;
        }
        return new DeviceVerificationPayload(userId, parts[1], parts[2], parts[3], deviceType, parts[5], parts[6]);
    }

    @Override
    public List<UserDevice> getDevicesForUser(UUID userId) {
        return userDeviceRepository.findByUserId(userId);
    }

    @Override
    @Transactional
    public void removeDevice(UUID userId, UUID deviceId) {
        UserDevice device = userDeviceRepository.findById(deviceId)
                .orElseThrow(() -> new ResourceNotFoundException("Device not found."));
        if (!device.getUser().getId().equals(userId)) {
            // Not the caller's: answer exactly as for a missing id (no existence oracle).
            throw new ResourceNotFoundException("Device not found.");
        }
        userDeviceRepository.deleteById(deviceId);
        // A device that is no longer trusted must not stay signed in.
        tokenService.revokeSessionsForDevice(userId, device.getFingerprint());
    }
}
