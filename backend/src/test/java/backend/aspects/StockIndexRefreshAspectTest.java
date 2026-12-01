package backend.aspects;

import backend.events.ProductIndexRefreshEvent;
import backend.repositories.ProductVariantRepository;
import backend.testutil.TestIds;
import org.aspectj.lang.JoinPoint;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;

import java.util.Optional;
import java.util.UUID;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class StockIndexRefreshAspectTest {

    private static final UUID PRODUCT_ID = TestIds.uuid(1);
    private static final UUID VARIANT_ID = TestIds.uuid(2);

    private ApplicationEventPublisher publisher;
    private ProductVariantRepository variantRepository;
    private StockIndexRefreshAspect aspect;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        publisher = mock(ApplicationEventPublisher.class);
        variantRepository = mock(ProductVariantRepository.class);
        ObjectProvider<ProductVariantRepository> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(variantRepository);
        aspect = new StockIndexRefreshAspect(publisher, provider);
    }

    @Test
    void productStockChange_enqueuesRefresh() {
        aspect.afterProductStockChange(joinPoint(PRODUCT_ID, 3), 1);
        verify(publisher).publishEvent(ProductIndexRefreshEvent.of(PRODUCT_ID));
    }

    @Test
    void noRowsChanged_enqueuesNothing() {
        aspect.afterProductStockChange(joinPoint(PRODUCT_ID, 3), 0);
        aspect.afterVariantStockChange(joinPoint(VARIANT_ID, 3), 0);
        verifyNoInteractions(publisher, variantRepository);
    }

    @Test
    void variantStockChange_refreshesTheOwningProduct() {
        when(variantRepository.findProductIdById(VARIANT_ID)).thenReturn(Optional.of(PRODUCT_ID));

        aspect.afterVariantStockChange(joinPoint(VARIANT_ID, -1), 1);

        verify(publisher).publishEvent(ProductIndexRefreshEvent.of(PRODUCT_ID));
    }

    @Test
    void variantWithoutProduct_enqueuesNothing() {
        when(variantRepository.findProductIdById(VARIANT_ID)).thenReturn(Optional.empty());

        aspect.afterVariantStockChange(joinPoint(VARIANT_ID, 1), 1);

        verifyNoInteractions(publisher);
    }

    private JoinPoint joinPoint(Object... args) {
        JoinPoint jp = mock(JoinPoint.class);
        when(jp.getArgs()).thenReturn(args);
        return jp;
    }
}
