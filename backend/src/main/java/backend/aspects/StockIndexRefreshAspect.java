package backend.aspects;

import backend.events.ProductIndexRefreshEvent;
import backend.repositories.ProductVariantRepository;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.annotation.AfterReturning;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Enqueues a search-index refresh whenever product or variant stock actually changes.
 *
 * <p>Stock is mutated through a handful of atomic repository updates ({@code decrementStock},
 * {@code restoreStock}, {@code adjustStock}) called from orders, returns, restocks, purchase
 * orders, replacements and manual adjustments. Hooking the repository methods — rather than
 * every caller — guarantees the {@code stock}/{@code inStock} search fields can't be forgotten by
 * a new stock path. The refresh event is handled synchronously, so the outbox row is written in
 * the caller's transaction and rolls back with it. A 0 row count (nothing changed) is ignored.
 */
@Aspect
@Component
public class StockIndexRefreshAspect {

    private final ApplicationEventPublisher eventPublisher;
    /** Lazy: this aspect advises ProductVariantRepository itself, so it must not be a constructor-time dependency. */
    private final ObjectProvider<ProductVariantRepository> variantRepository;

    public StockIndexRefreshAspect(ApplicationEventPublisher eventPublisher,
                                   ObjectProvider<ProductVariantRepository> variantRepository) {
        this.eventPublisher = eventPublisher;
        this.variantRepository = variantRepository;
    }

    @AfterReturning(
            pointcut = "execution(int backend.repositories.ProductRepository.decrementStock(..))"
                    + " || execution(int backend.repositories.ProductRepository.restoreStock(..))"
                    + " || execution(int backend.repositories.ProductRepository.adjustStock(..))",
            returning = "rows")
    public void afterProductStockChange(JoinPoint joinPoint, int rows) {
        if (rows > 0 && joinPoint.getArgs()[0] instanceof UUID productId) {
            eventPublisher.publishEvent(ProductIndexRefreshEvent.of(productId));
        }
    }

    @AfterReturning(
            pointcut = "execution(int backend.repositories.ProductVariantRepository.decrementStock(..))"
                    + " || execution(int backend.repositories.ProductVariantRepository.restoreStock(..))"
                    + " || execution(int backend.repositories.ProductVariantRepository.adjustStock(..))",
            returning = "rows")
    public void afterVariantStockChange(JoinPoint joinPoint, int rows) {
        if (rows > 0 && joinPoint.getArgs()[0] instanceof UUID variantId) {
            variantRepository.getObject().findProductIdById(variantId)
                    .ifPresent(productId -> eventPublisher.publishEvent(ProductIndexRefreshEvent.of(productId)));
        }
    }
}
