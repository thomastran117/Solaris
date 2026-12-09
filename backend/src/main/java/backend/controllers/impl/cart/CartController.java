package backend.controllers.impl.cart;

import backend.annotations.requireAuth.RequireAuth;
import backend.dtos.requests.cart.CartItemRequest;
import backend.dtos.requests.cart.MergeCartRequest;
import backend.dtos.responses.cart.CartResponse;
import backend.services.intf.cart.CartService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** The signed-in buyer's own cart. Every call returns the whole cart. */
@RestController
@RequestMapping("/cart")
@RequireAuth
public class CartController {

    private final CartService cartService;

    public CartController(CartService cartService) {
        this.cartService = cartService;
    }

    @GetMapping("")
    public ResponseEntity<CartResponse> getCart() {
        return ResponseEntity.ok(cartService.getCart(userId()));
    }

    @PutMapping("/items")
    public ResponseEntity<CartResponse> putItem(@Valid @RequestBody CartItemRequest request) {
        return ResponseEntity.ok(cartService.putItem(userId(), request));
    }

    @DeleteMapping("/items/{itemId}")
    public ResponseEntity<CartResponse> removeItem(@PathVariable UUID itemId) {
        return ResponseEntity.ok(cartService.removeItem(userId(), itemId));
    }

    @DeleteMapping("")
    public ResponseEntity<CartResponse> clear() {
        return ResponseEntity.ok(cartService.clear(userId()));
    }

    @PostMapping("/merge")
    public ResponseEntity<CartResponse> merge(@Valid @RequestBody MergeCartRequest request) {
        return ResponseEntity.ok(cartService.merge(userId(), request));
    }

    private static UUID userId() {
        return (UUID) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
    }
}
