package backend.events;

import java.util.Set;

/**
 * Asks the Next.js storefront to drop cached pages carrying these tags (for example
 * {@code collection:<slug>}). Publish it after the change has committed; delivery is best
 * effort, with the storefront's 60 s ISR window as the backstop.
 */
public record StorefrontRevalidationEvent(Set<String> tags) {

    public StorefrontRevalidationEvent {
        tags = tags == null ? Set.of() : Set.copyOf(tags);
    }
}
