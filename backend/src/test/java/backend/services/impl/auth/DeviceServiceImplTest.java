package backend.services.impl.auth;

import backend.configurations.environment.EnvironmentSetting;
import backend.exceptions.http.BadRequestException;
import backend.exceptions.http.ResourceNotFoundException;
import backend.http.ClientInfo;
import backend.http.DeviceType;
import backend.models.core.User;
import backend.models.core.UserDevice;
import backend.repositories.UserDeviceRepository;
import backend.repositories.UserRepository;
import backend.exceptions.http.TokenInvalidException;
import backend.exceptions.http.TokenUsedException;
import backend.services.intf.auth.DeviceService;
import backend.services.intf.auth.TokenService;
import backend.testutil.InMemoryCacheService;
import backend.services.intf.support.EmailService;
import backend.testutil.TestIds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DeviceServiceImplTest {

    private UserDeviceRepository userDeviceRepository;
    private UserRepository userRepository;
    private InMemoryCacheService cache;
    private TokenService tokenService;
    private EmailService emailService;
    private EnvironmentSetting env;
    private EnvironmentSetting.Email emailConf;
    private DeviceServiceImpl service;

    private static final ClientInfo CLIENT_INFO = new ClientInfo(
            "1.2.3.4", DeviceType.DESKTOP, "Chrome", "Windows", "Mozilla/5.0 (Windows NT 10.0)"
    );

    @BeforeEach
    void setUp() {
        userDeviceRepository = mock(UserDeviceRepository.class);
        userRepository = mock(UserRepository.class);
        cache = new InMemoryCacheService();
        tokenService = mock(TokenService.class);
        emailService = mock(EmailService.class);
        env = mock(EnvironmentSetting.class);
        emailConf = mock(EnvironmentSetting.Email.class);
        when(env.getEmail()).thenReturn(emailConf);
        when(emailConf.getDeviceVerificationTokenTtlSeconds()).thenReturn(600L);
        service = new DeviceServiceImpl(userDeviceRepository, userRepository, cache, emailService, env,
                new OneTimeTokenServiceImpl(cache), tokenService);
    }

    // ─── computeFingerprint ──────────────────────────────────────────────────

    @Test
    void computeFingerprint_nullInput_returnsHashOfEmptyString() {
        String fp1 = service.computeFingerprint(null);
        String fp2 = service.computeFingerprint("");
        assertEquals(fp1, fp2);
        assertNotNull(fp1);
    }

    @Test
    void computeFingerprint_sameInput_isIdempotent() {
        String ua = "Mozilla/5.0";
        assertEquals(service.computeFingerprint(ua), service.computeFingerprint(ua));
    }

    @Test
    void computeFingerprint_returns64HexChars() {
        String fp = service.computeFingerprint("any user agent string");
        assertEquals(64, fp.length());
        assertTrue(fp.matches("[0-9a-f]{64}"));
    }

    // ─── isKnownDevice ───────────────────────────────────────────────────────

    @Test
    void isKnownDevice_deviceFound_returnsTrue() {
        when(userDeviceRepository.findByUserIdAndFingerprint(TestIds.uuid(1), "fp"))
                .thenReturn(Optional.of(new UserDevice()));

        assertTrue(service.isKnownDevice(TestIds.uuid(1), "fp"));
    }

    @Test
    void isKnownDevice_deviceNotFound_returnsFalse() {
        when(userDeviceRepository.findByUserIdAndFingerprint(TestIds.uuid(1), "fp"))
                .thenReturn(Optional.empty());

        assertFalse(service.isKnownDevice(TestIds.uuid(1), "fp"));
    }

    // ─── recordDeviceSeen ────────────────────────────────────────────────────

    @Test
    void recordDeviceSeen_existingDevice_updatesLastSeenAtAndIp() {
        UserDevice existing = new UserDevice();
        existing.setLastIp("old-ip");
        String fp = service.computeFingerprint(CLIENT_INFO.userAgent());
        when(userDeviceRepository.findByUserIdAndFingerprint(TestIds.uuid(1), fp))
                .thenReturn(Optional.of(existing));

        service.recordDeviceSeen(TestIds.uuid(1), CLIENT_INFO);

        ArgumentCaptor<UserDevice> captor = ArgumentCaptor.forClass(UserDevice.class);
        verify(userDeviceRepository).save(captor.capture());
        assertEquals("1.2.3.4", captor.getValue().getLastIp());
        assertNotNull(captor.getValue().getLastSeenAt());
    }

    @Test
    void recordDeviceSeen_newDevice_insertsWithAllFields() {
        User userRef = new User();
        userRef.setId(TestIds.uuid(1));
        String fp = service.computeFingerprint(CLIENT_INFO.userAgent());
        when(userDeviceRepository.findByUserIdAndFingerprint(TestIds.uuid(1), fp))
                .thenReturn(Optional.empty());
        when(userRepository.getReferenceById(TestIds.uuid(1))).thenReturn(userRef);

        service.recordDeviceSeen(TestIds.uuid(1), CLIENT_INFO);

        ArgumentCaptor<UserDevice> captor = ArgumentCaptor.forClass(UserDevice.class);
        verify(userDeviceRepository).save(captor.capture());
        UserDevice saved = captor.getValue();
        assertEquals(fp, saved.getFingerprint());
        assertEquals(DeviceType.DESKTOP, saved.getDeviceType());
        assertEquals("Chrome", saved.getBrowser());
        assertEquals("Windows", saved.getOs());
        assertEquals("1.2.3.4", saved.getLastIp());
    }

    // ─── device verification tokens ──────────────────────────────────────────

    private String sentDeviceToken() {
        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendDeviceVerificationEmail(eq("u@test.com"), token.capture(),
                eq("Chrome"), eq("Windows"), eq("1.2.3.4"));
        return token.getValue();
    }

    @Test
    void deviceToken_roundTripsTheClientDetails_andIsStoredOnlyHashed() {
        UUID userId = TestIds.uuid(1);
        service.initiateDeviceVerification(userId, "u@test.com", CLIENT_INFO);
        String token = sentDeviceToken();
        cache.keys().forEach(k -> assertFalse(k.contains(token), "raw token in key " + k));

        DeviceService.DeviceVerificationPayload payload = service.consumeDeviceVerificationToken(token);

        assertEquals(userId, payload.userId());
        assertEquals("Chrome", payload.browser());
        assertEquals("Windows", payload.os());
        assertEquals(DeviceType.DESKTOP, payload.deviceType());
        assertEquals("1.2.3.4", payload.ip());
        assertEquals(CLIENT_INFO.userAgent(), payload.userAgent());
    }

    @Test
    void deviceToken_isSingleUse() {
        service.initiateDeviceVerification(TestIds.uuid(1), "u@test.com", CLIENT_INFO);
        String token = sentDeviceToken();
        service.consumeDeviceVerificationToken(token);

        assertThrows(TokenUsedException.class, () -> service.consumeDeviceVerificationToken(token));
    }

    @Test
    void consumeDeviceVerificationToken_nullBlankOrUnknown_isInvalid() {
        assertThrows(TokenInvalidException.class, () -> service.consumeDeviceVerificationToken(null));
        assertThrows(TokenInvalidException.class, () -> service.consumeDeviceVerificationToken(" "));
        assertThrows(TokenInvalidException.class, () -> service.consumeDeviceVerificationToken("nope"));
    }

    @Test
    void legacyRawToken_isStillRedeemed() {
        String payload = TestIds.uuid(1) + "|fp|Chrome|Windows|DESKTOP|1.2.3.4|UA";
        cache.set(DeviceServiceImpl.LEGACY_DEVICE_VERIFY_PREFIX + "old", payload, 600);

        assertEquals(TestIds.uuid(1), service.consumeDeviceVerificationToken("old").userId());
    }

    @Test
    void malformedPayload_isBadRequest() {
        cache.set(DeviceServiceImpl.LEGACY_DEVICE_VERIFY_PREFIX + "short", "a|b|c", 600);
        cache.set(DeviceServiceImpl.LEGACY_DEVICE_VERIFY_PREFIX + "baduser", "nope|fp|C|W|DESKTOP|ip|ua", 600);

        assertThrows(BadRequestException.class, () -> service.consumeDeviceVerificationToken("short"));
        assertThrows(BadRequestException.class, () -> service.consumeDeviceVerificationToken("baduser"));
    }

    // ─── getDevicesForUser ───────────────────────────────────────────────────

    @Test
    void getDevicesForUser_delegatesToRepository() {
        UserDevice d1 = new UserDevice();
        when(userDeviceRepository.findByUserId(TestIds.uuid(1))).thenReturn(List.of(d1));

        List<UserDevice> result = service.getDevicesForUser(TestIds.uuid(1));

        assertEquals(1, result.size());
        assertSame(d1, result.get(0));
    }

    // ─── removeDevice ────────────────────────────────────────────────────────

    @Test
    void removeDevice_ownerCanRemoveDevice() {
        User owner = new User();
        owner.setId(TestIds.uuid(1));
        UserDevice device = new UserDevice();
        device.setUser(owner);
        device.setFingerprint("fp-laptop");
        when(userDeviceRepository.findById(TestIds.uuid(10))).thenReturn(Optional.of(device));

        service.removeDevice(TestIds.uuid(1), TestIds.uuid(10));

        verify(userDeviceRepository).deleteById(TestIds.uuid(10));
        // An untrusted device must not stay signed in.
        verify(tokenService).revokeSessionsForDevice(TestIds.uuid(1), "fp-laptop");
    }

    @Test
    void removeDevice_nonOwner_throwsNotFound() {
        User owner = new User();
        owner.setId(TestIds.uuid(1));
        UserDevice device = new UserDevice();
        device.setUser(owner);
        when(userDeviceRepository.findById(TestIds.uuid(10))).thenReturn(Optional.of(device));

        assertThrows(ResourceNotFoundException.class,
                () -> service.removeDevice(TestIds.uuid(2), TestIds.uuid(10)));
        verify(userDeviceRepository, never()).deleteById(any());
    }

    @Test
    void removeDevice_deviceNotFound_throwsResourceNotFound() {
        when(userDeviceRepository.findById(TestIds.uuid(99))).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> service.removeDevice(TestIds.uuid(1), TestIds.uuid(99)));
        verify(userDeviceRepository, never()).deleteById(any());
    }
}
