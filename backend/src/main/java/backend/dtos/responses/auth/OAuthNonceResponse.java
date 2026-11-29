package backend.dtos.responses.auth;

/** A single-use nonce to pass to the provider's authorize request as {@code nonce}. */
public record OAuthNonceResponse(String nonce, long expiresIn) {}
