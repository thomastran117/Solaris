package backend.dtos.responses.auth;

import java.time.Instant;

/**
 * One of the caller's signed-in sessions. {@code id} identifies it for revocation only; it is
 * not a credential. {@code current} marks the session that made this request.
 */
public record SessionResponse(
        String id,
        String browser,
        String os,
        String deviceType,
        String ipAddress,
        Instant createdAt,
        Instant lastUsedAt,
        boolean current
) {}
