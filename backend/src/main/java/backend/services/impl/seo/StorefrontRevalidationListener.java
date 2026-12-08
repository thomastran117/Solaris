package backend.services.impl.seo;

import backend.events.StorefrontRevalidationEvent;
import jakarta.annotation.PreDestroy;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Sends {@link StorefrontRevalidationEvent}s to the storefront off the caller's thread, so a slow
 * or unreachable storefront never delays the request that changed the data. Best effort by
 * design (cache freshness, not business state); the ISR window is the backstop.
 */
@Component
public class StorefrontRevalidationListener {

    private final StorefrontRevalidationClient client;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "storefront-revalidate");
        t.setDaemon(true);
        return t;
    });

    public StorefrontRevalidationListener(StorefrontRevalidationClient client) {
        this.client = client;
    }

    @EventListener
    public void onRevalidate(StorefrontRevalidationEvent event) {
        if (!client.isEnabled() || event.tags().isEmpty()) return;
        try {
            executor.submit(() -> client.revalidateQuietly(event.tags()));
        } catch (RejectedExecutionException ignored) {
            // Shutting down — the ISR window refreshes the page.
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdown();
    }
}
