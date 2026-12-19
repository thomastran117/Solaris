package backend.services.impl.cart;

import backend.dtos.requests.cart.CartItemRequest;
import backend.dtos.requests.cart.MergeCartRequest;
import backend.dtos.requests.order.CreateOrderRequest.KitSelectionRequest;
import backend.exceptions.http.BadRequestException;
import backend.exceptions.http.ResourceNotFoundException;
import backend.models.core.CartItem;
import backend.models.core.Company;
import backend.models.core.KitSlot;
import backend.models.core.KitSlotChoice;
import backend.models.core.OrderItem;
import backend.models.core.OrderKitSelection;
import backend.models.core.Product;
import backend.models.core.ProductKit;
import backend.models.core.ProductVariant;
import backend.models.enums.ProductStatus;
import backend.repositories.CartItemRepository;
import backend.repositories.CartRepository;
import backend.repositories.ProductKitRepository;
import backend.repositories.ProductRepository;
import backend.repositories.ProductVariantRepository;
import backend.testutil.TestIds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CartServiceImplTest {

    private static final UUID USER_ID = TestIds.uuid(1);
    private static final UUID PRODUCT_ID = TestIds.uuid(2);
    private static final UUID VARIANT_ID = TestIds.uuid(3);
    private static final UUID KIT_ID = TestIds.uuid(4);
    private static final UUID SLOT_ID = TestIds.uuid(5);

    private final CartRepository carts = mock(CartRepository.class);
    private final CartItemRepository items = mock(CartItemRepository.class);
    private final ProductRepository products = mock(ProductRepository.class);
    private final ProductVariantRepository variants = mock(ProductVariantRepository.class);
    private final ProductKitRepository kits = mock(ProductKitRepository.class);
    private final CartServiceImpl service = new CartServiceImpl(carts, items, products, variants, kits);

    private final List<CartItem> stored = new ArrayList<>();
    private Product product;

    @BeforeEach
    void setUp() {
        Company company = new Company();
        company.setId(TestIds.uuid(9));
        product = new Product();
        product.setId(PRODUCT_ID);
        product.setCompany(company);
        product.setName("Lamp");
        product.setPrice(new BigDecimal("20.00"));
        product.setStatus(ProductStatus.ACTIVE);
        when(products.findById(PRODUCT_ID)).thenReturn(Optional.of(product));
        when(items.findAllByUserIdOrderByAddedAtAscIdAsc(USER_ID)).thenAnswer(inv -> List.copyOf(stored));
        when(items.save(any())).thenAnswer(inv -> {
            stored.add(inv.getArgument(0));
            return inv.getArgument(0);
        });
        when(carts.lock(eq(USER_ID), any())).thenReturn(1);
    }

    @Test
    void putItem_addsThenSetsTheQuantity_andKeepsTheAcceptedPrice() {
        service.putItem(USER_ID, productLine(null, 2));
        product.setPrice(new BigDecimal("30.00"));
        var cart = service.putItem(USER_ID, productLine(null, 5));

        assertEquals(1, cart.items().size());
        assertEquals(5, cart.items().get(0).quantity());
        assertEquals(new BigDecimal("20.00"), cart.items().get(0).unitPrice());

        CartItemRequest accepted = productLine(null, 5);
        accepted.setUnitPrice(new BigDecimal("30.00"));
        assertEquals(new BigDecimal("30.00"), service.putItem(USER_ID, accepted).items().get(0).unitPrice());
    }

    @Test
    void putItem_usesTheVariantsPriceAndTitle() {
        ProductVariant variant = new ProductVariant();
        variant.setPrice(new BigDecimal("25.00"));
        variant.setOption1("Red");
        variant.setOption2("XL");
        when(variants.findByIdAndProductId(VARIANT_ID, PRODUCT_ID)).thenReturn(Optional.of(variant));

        var line = service.putItem(USER_ID, productLine(VARIANT_ID, 1)).items().get(0);

        assertEquals("Red / XL", line.detail());
        assertEquals(new BigDecimal("25.00"), line.unitPrice());
    }

    @Test
    void putItem_rejectsWhatCannotBeBought() {
        assertThrows(ResourceNotFoundException.class, () -> service.putItem(USER_ID, productLine(VARIANT_ID, 1)));
        when(variants.existsByProductId(PRODUCT_ID)).thenReturn(true);
        assertThrows(BadRequestException.class, () -> service.putItem(USER_ID, productLine(null, 1)));
        product.setPurchasable(false);
        assertThrows(ResourceNotFoundException.class, () -> service.putItem(USER_ID, productLine(null, 1)));
        verify(items, never()).save(any());
    }

    @Test
    void fullCart_rejectsANewLineAndSkipsItInAMerge() {
        for (int i = 0; i < CartServiceImpl.MAX_LINES; i++) {
            CartItem filler = new CartItem();
            filler.setLineKey("filler-" + i);
            stored.add(filler);
        }

        assertThrows(BadRequestException.class, () -> service.putItem(USER_ID, productLine(null, 1)));
        assertEquals(1, service.merge(USER_ID, mergeOf(productLine(null, 1))).skippedItems());
    }

    @Test
    void merge_keepsTheLargerQuantity_andSkipsMissingProducts() {
        service.putItem(USER_ID, productLine(null, 3));
        CartItemRequest missing = productLine(null, 1);
        missing.setProductId(TestIds.uuid(99));

        assertEquals(3, service.merge(USER_ID, mergeOf(productLine(null, 2))).items().get(0).quantity());
        var cart = service.merge(USER_ID, mergeOf(productLine(null, 7), missing));
        assertEquals(7, cart.items().get(0).quantity());
        assertEquals(1, cart.skippedItems());
    }

    @Test
    void removeOrdered_matchesProductAndKitLines() {
        ProductKit kit = kit();
        when(kits.findById(KIT_ID)).thenReturn(Optional.of(kit));
        service.putItem(USER_ID, productLine(null, 1));
        KitSelectionRequest selection = new KitSelectionRequest();
        selection.setSlotId(SLOT_ID);
        selection.setProductId(PRODUCT_ID);
        CartItemRequest kitLine = new CartItemRequest();
        kitLine.setKitId(KIT_ID);
        kitLine.setKitSelections(List.of(selection));
        kitLine.setQuantity(1);
        assertEquals("Bulb: Lamp", service.putItem(USER_ID, kitLine).items().get(1).detail());

        OrderItem orderedProduct = new OrderItem();
        orderedProduct.setProduct(product);
        OrderKitSelection ordered = new OrderKitSelection();
        ordered.setSlot(kit.getSlots().get(0));
        ordered.setProduct(product);
        ordered.setQuantity(1);
        OrderItem orderedKit = new OrderItem();
        orderedKit.setKit(kit);
        orderedKit.setKitSelections(List.of(ordered));
        service.removeOrdered(USER_ID, List.of(orderedProduct, orderedKit, new OrderItem()));

        verify(items).deleteLines(USER_ID, Set.of(stored.get(0).getLineKey(), stored.get(1).getLineKey()));
    }

    @Test
    void withoutACart_thereIsNothingToDelete() {
        when(carts.lock(eq(USER_ID), any())).thenReturn(0);

        service.clear(USER_ID);
        service.removeItem(USER_ID, TestIds.uuid(50));

        verify(items, never()).deleteAllOwned(any());
        verify(items, never()).deleteOwned(any(), any());
    }

    private ProductKit kit() {
        KitSlotChoice choice = new KitSlotChoice();
        choice.setProduct(product);
        KitSlot slot = new KitSlot();
        slot.setId(SLOT_ID);
        slot.setName("Bulb");
        slot.setChoices(List.of(choice));
        ProductKit kit = new ProductKit();
        kit.setId(KIT_ID);
        kit.setName("Kit");
        kit.setCompany(product.getCompany());
        kit.setStatus(ProductStatus.ACTIVE);
        kit.setListed(true);
        kit.setSlots(List.of(slot));
        return kit;
    }

    private static CartItemRequest productLine(UUID variantId, int quantity) {
        CartItemRequest request = new CartItemRequest();
        request.setProductId(PRODUCT_ID);
        request.setVariantId(variantId);
        request.setQuantity(quantity);
        return request;
    }

    private static MergeCartRequest mergeOf(CartItemRequest... lines) {
        MergeCartRequest request = new MergeCartRequest();
        request.setItems(List.of(lines));
        return request;
    }
}
