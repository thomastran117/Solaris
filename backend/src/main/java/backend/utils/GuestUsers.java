package backend.utils;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;

/** Conventions for the users rows behind guest orders. */
public final class GuestUsers {

    /** {@code .invalid} can never be a real domain (RFC 2606). */
    private static final String PLACEHOLDER_DOMAIN = "@guest.invalid";

    private GuestUsers() {}

    public static String newPlaceholderEmail() {
        return UUID.randomUUID() + PLACEHOLDER_DOMAIN;
    }

    public static boolean isPlaceholder(String email) {
        return email != null && email.toLowerCase(Locale.ROOT).endsWith(PLACEHOLDER_DOMAIN);
    }

    public static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Stands in for the account id in risk checks. A guest's users row does not survive a refused
     * order, so an email confirmation has to be tied to the address itself.
     */
    public static UUID riskSubject(String contactEmail) {
        return UUID.nameUUIDFromBytes(("guest:" + normalizeEmail(contactEmail)).getBytes(StandardCharsets.UTF_8));
    }
}
