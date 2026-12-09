package backend.services.impl.cart;

import backend.dtos.requests.cart.CartItemRequest;
import backend.dtos.requests.cart.MergeCartRequest;
import backend.dtos.responses.cart.CartResponse;
import backend.exceptions.http.AppHttpException;
import backend.exceptions.http.BadRequestException;
import backend.exceptions.http.ResourceNotFoundException;
import backend.models.core.CartItem;
import backend.models.core.CartItem.KitSelection;
import backend.models.core.OrderItem;
import backend.models.core.Product;
import backend.models.core.ProductKit;
import backend.models.core.ProductVariant;
import backend.models.enums.ProductStatus;
import backend.repositories.CartItemRepository;
import backend.repositories.CartRepository;
import backend.repositories.ProductKitRepository;
import backend.repositories.ProductRepository;
import backend.repositories.ProductVariantRepository;
import backend.services.intf.cart.CartService;
import backend.services.pricing.KitPricing;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
public class CartServiceImpl implements CartService {

    static final int MAX_LINES = 100;
    private static final int MAX_DETAIL_LENGTH = 1000;

    private final CartRepository cartRepository;
    private final CartItemRepository itemRepository;
    private final ProductRepository productRepository;
    private final ProductVariantRepository variantRepository;
    private final ProductKitRepository kitRepository;

    public CartServiceImpl(
            CartRepository cartRepository,
            CartItemRepository itemRepository,
            ProductRepository productRepository,
            ProductVariantRepository variantRepository,
            ProductKitRepository kitRepository) {
        this.cartRepository = cartRepository;
        this.itemRepository = itemRepository;
        this.productRepository = productRepository;
        this.variantRepository = variantRepository;
        this.kitRepository = kitRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public CartResponse getCart(UUID userId) {
        return load(userId, 0);
    }

    @Override
    @Transactional
    public CartResponse putItem(UUID userId, CartItemRequest request) {
        CartItem line = describe(request);
        Map<String, CartItem> cart = lockAndLoad(userId);
        CartItem existing = cart.get(line.getLineKey());
        if (existing == null && cart.size() >= MAX_LINES) {
            throw new BadRequestException("Your cart is full (" + MAX_LINES + " different items)");
        }
        if (existing == null) {
            add(userId, line, request);
        } else {
            existing.setQuantity(request.getQuantity());
            if (request.getUnitPrice() != null) existing.setUnitPrice(request.getUnitPrice());
            existing.setName(line.getName());
            existing.setDetail(line.getDetail());
            existing.setThumbnailUrl(line.getThumbnailUrl());
            existing.setCurrency(line.getCurrency());
        }
        return load(userId, 0);
    }

    @Override
    @Transactional
    public CartResponse removeItem(UUID userId, UUID itemId) {
        if (cartRepository.lock(userId, Instant.now()) > 0) {
            itemRepository.deleteOwned(userId, itemId);
        }
        return load(userId, 0);
    }

    @Override
    @Transactional
    public CartResponse clear(UUID userId) {
        if (cartRepository.lock(userId, Instant.now()) > 0) {
            itemRepository.deleteAllOwned(userId);
        }
        return new CartResponse(List.of(), 0);
    }

    @Override
    @Transactional
    public CartResponse merge(UUID userId, MergeCartRequest request) {
        Map<String, CartItem> cart = lockAndLoad(userId);
        int skipped = 0;
        for (CartItemRequest item : request.getItems()) {
            CartItem line;
            try {
                line = describe(item);
            } catch (AppHttpException e) {
                skipped++;
                continue;
            }
            CartItem existing = cart.get(line.getLineKey());
            if (existing != null) {
                existing.setQuantity(Math.max(existing.getQuantity(), item.getQuantity()));
            } else if (cart.size() >= MAX_LINES) {
                skipped++;
            } else {
                cart.put(line.getLineKey(), add(userId, line, item));
            }
        }
        return load(userId, skipped);
    }

    @Override
    @Transactional
    public void removeOrdered(UUID userId, Collection<OrderItem> orderItems) {
        Set<String> lineKeys = orderItems.stream()
                .map(CartLineKeys::of)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (!lineKeys.isEmpty() && cartRepository.lock(userId, Instant.now()) > 0) {
            itemRepository.deleteLines(userId, lineKeys);
        }
    }

    // -------------------------------------------------------------------------

    private Map<String, CartItem> lockAndLoad(UUID userId) {
        cartRepository.lockOrCreate(userId, Instant.now());
        return itemRepository.findAllByUserIdOrderByAddedAtAscIdAsc(userId).stream()
                .collect(Collectors.toMap(CartItem::getLineKey, Function.identity()));
    }

    private CartItem add(UUID userId, CartItem line, CartItemRequest request) {
        line.setUserId(userId);
        line.setQuantity(request.getQuantity());
        if (request.getUnitPrice() != null) line.setUnitPrice(request.getUnitPrice());
        line.setAddedAt(Instant.now());
        return itemRepository.save(line);
    }

    /**
     * Looks up what the request refers to and fills in everything but the quantity.
     *
     * @throws AppHttpException when it cannot be bought. Stock is not checked: the quote reports it
     */
    private CartItem describe(CartItemRequest request) {
        return request.getKitId() != null ? describeKit(request) : describeProduct(request);
    }

    private CartItem describeProduct(CartItemRequest request) {
        Product product = productRepository.findById(request.getProductId())
                .filter(p -> p.getStatus() == ProductStatus.ACTIVE && p.isPurchasable())
                .orElseThrow(() -> new ResourceNotFoundException("This product is not available for purchase"));
        ProductVariant variant = null;
        if (request.getVariantId() != null) {
            variant = variantRepository.findByIdAndProductId(request.getVariantId(), product.getId())
                    .filter(ProductVariant::isPurchasable)
                    .orElseThrow(() -> new ResourceNotFoundException("This variant is not available for purchase"));
        } else if (variantRepository.existsByProductId(product.getId())) {
            throw new BadRequestException("Choose a variant of '" + product.getName() + "'");
        }

        CartItem line = new CartItem();
        line.setLineKey(CartLineKeys.product(product.getId(), request.getVariantId()));
        line.setProductId(product.getId());
        line.setVariantId(request.getVariantId());
        line.setUnitPrice(variant != null ? variant.getPrice() : product.getPrice());
        line.setCurrency(product.getCurrency());
        line.setCompanyId(product.getCompany().getId());
        line.setName(product.getName());
        line.setDetail(variant != null ? variantTitle(variant) : null);
        line.setThumbnailUrl(product.getThumbnailUrl());
        return line;
    }

    private CartItem describeKit(CartItemRequest request) {
        ProductKit kit = kitRepository.findById(request.getKitId())
                .filter(k -> k.getStatus() == ProductStatus.ACTIVE && k.isListed())
                .orElseThrow(() -> new ResourceNotFoundException("This kit is not available for purchase"));
        KitPricing pricing = KitPricing.resolve(kit,
                request.getKitSelections() != null ? request.getKitSelections() : List.of());
        List<KitSelection> selections = pricing.components().stream()
                .map(c -> new KitSelection(c.slot().getId(), c.product().getId(),
                        c.variant() != null ? c.variant().getId() : null, c.quantity()))
                .toList();
        String detail = pricing.components().stream()
                .map(c -> c.slot().getName() + ": " + c.product().getName())
                .collect(Collectors.joining(" · "));

        CartItem line = new CartItem();
        line.setLineKey(CartLineKeys.kit(kit.getId(), selections));
        line.setKitId(kit.getId());
        line.setKitSelections(selections);
        line.setUnitPrice(pricing.unitPrice());
        line.setCurrency(kit.getCurrency());
        line.setCompanyId(kit.getCompany().getId());
        line.setName(kit.getName());
        line.setDetail(detail.length() > MAX_DETAIL_LENGTH ? detail.substring(0, MAX_DETAIL_LENGTH) : detail);
        line.setThumbnailUrl(kit.getThumbnailUrl());
        return line;
    }

    private static String variantTitle(ProductVariant variant) {
        String title = Stream.of(variant.getOption1(), variant.getOption2(), variant.getOption3())
                .filter(Objects::nonNull)
                .collect(Collectors.joining(" / "));
        return title.isBlank() ? null : title;
    }

    private CartResponse load(UUID userId, int skipped) {
        return new CartResponse(itemRepository.findAllByUserIdOrderByAddedAtAscIdAsc(userId).stream()
                .map(i -> new CartResponse.Item(i.getId(), i.getProductId(), i.getVariantId(), i.getKitId(),
                        i.getKitSelections(), i.getQuantity(), i.getUnitPrice(), i.getCurrency(),
                        i.getCompanyId(), i.getName(), i.getDetail(), i.getThumbnailUrl()))
                .toList(), skipped);
    }
}
