package backend.controllers.impl.checkout;

import backend.dtos.requests.checkout.CheckoutShippingRequest;
import backend.dtos.responses.checkout.CheckoutShippingResponse;
import backend.http.ClientRequestContext;
import backend.services.intf.RateLimitService;
import backend.services.intf.checkout.CheckoutShippingService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/checkout")
public class CheckoutController {

    // Carrier lookups cost money, so cap them per buyer.
    private static final int SHIPPING_RATE_LIMIT = 20;
    private static final int SHIPPING_RATE_WINDOW_SECONDS = 60;

    private final CheckoutShippingService checkoutShippingService;
    private final RateLimitService rateLimitService;

    public CheckoutController(CheckoutShippingService checkoutShippingService, RateLimitService rateLimitService) {
        this.checkoutShippingService = checkoutShippingService;
        this.rateLimitService = rateLimitService;
    }

    @PostMapping("/shipping-rates")
    public ResponseEntity<CheckoutShippingResponse> shippingRates(
            @Valid @RequestBody CheckoutShippingRequest request, HttpServletRequest http) {
        // Open to guests, who are told apart by their address.
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String buyer = auth != null && auth.getPrincipal() instanceof UUID userId
                ? userId.toString() : "ip:" + ClientRequestContext.clientIp(http);
        rateLimitService.enforce("checkout:shipping-rates", buyer,
                SHIPPING_RATE_LIMIT, SHIPPING_RATE_WINDOW_SECONDS);
        return ResponseEntity.ok(checkoutShippingService.quote(request));
    }
}
