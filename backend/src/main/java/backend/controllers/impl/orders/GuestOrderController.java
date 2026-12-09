package backend.controllers.impl.orders;

import backend.dtos.requests.order.GuestOrderLinkRequest;
import backend.dtos.requests.order.GuestOrderRequest;
import backend.dtos.requests.return_.BuyerInitiateReturnRequest;
import backend.dtos.responses.order.GuestOrderResponse;
import backend.dtos.responses.order.OrderResponse;
import backend.dtos.responses.return_.ReturnResponse;
import backend.exceptions.http.BadRequestException;
import backend.exceptions.http.CaptchaRejectedException;
import backend.exceptions.http.ResourceNotFoundException;
import backend.http.ClientRequestContext;
import backend.services.intf.CaptchaService;
import backend.services.intf.RateLimitService;
import backend.services.intf.orders.GuestOrderService;
import backend.services.intf.orders.OrderService;
import backend.services.intf.returns.ReturnService;
import backend.utilities.TokenHashing;
import backend.utils.GuestUsers;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Orders without an account. No session is involved: creating an order needs a captcha, and
 * everything else the order's own token.
 */
@RestController
@RequestMapping("/guest/orders")
public class GuestOrderController {

    private static final String TOKEN_HEADER = "X-Order-Token";
    private static final int MIN_KEY_LENGTH = 16;
    private static final int WINDOW_SECONDS = 600;
    private static final int PER_IP_LIMIT = 10;
    private static final int PER_EMAIL_LIMIT = 5;

    private final GuestOrderService guestOrderService;
    private final OrderService orderService;
    private final ReturnService returnService;
    private final CaptchaService captchaService;
    private final RateLimitService rateLimitService;
    private final boolean enabled;

    public GuestOrderController(
            GuestOrderService guestOrderService,
            OrderService orderService,
            ReturnService returnService,
            CaptchaService captchaService,
            RateLimitService rateLimitService,
            @Value("${app.checkout.guest-enabled:true}") boolean enabled) {
        this.guestOrderService = guestOrderService;
        this.orderService = orderService;
        this.returnService = returnService;
        this.captchaService = captchaService;
        this.rateLimitService = rateLimitService;
        this.enabled = enabled;
    }

    /** Turning guest checkout off stops new orders. Existing ones stay reachable. */
    @PostMapping
    public ResponseEntity<GuestOrderResponse> create(
            @Valid @RequestBody GuestOrderRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        if (!enabled) throw new ResourceNotFoundException("Guest checkout is not available");
        // A repeated request gets back an order and its access token, so the key must not be guessable.
        if (idempotencyKey == null || idempotencyKey.length() < MIN_KEY_LENGTH) {
            throw new BadRequestException("An Idempotency-Key of at least " + MIN_KEY_LENGTH + " characters is required");
        }
        // Before the captcha, which can be used only once: a retry after a lost response must succeed.
        Optional<GuestOrderResponse> prior =
                guestOrderService.findForKey(request.contactEmail(), request.order(), idempotencyKey);
        if (prior.isPresent()) return ResponseEntity.ok(prior.get());

        limit("guest:order", request.contactEmail(), http);
        requireCaptcha(request.captcha(), http);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(guestOrderService.create(request.contactEmail(), request.order(), idempotencyKey));
    }

    /** Always 202, so it cannot be used to find out who ordered what. */
    @PostMapping("/resend-link")
    public ResponseEntity<Void> resendLink(@Valid @RequestBody GuestOrderLinkRequest request, HttpServletRequest http) {
        limit("guest:link", request.contactEmail(), http);
        requireCaptcha(request.captcha(), http);
        guestOrderService.resendLink(request.orderId(), request.contactEmail());
        return ResponseEntity.accepted().build();
    }

    @GetMapping("/{id}")
    public ResponseEntity<OrderResponse> get(
            @PathVariable UUID id, @RequestHeader(name = TOKEN_HEADER, required = false) String token) {
        return ResponseEntity.ok(orderService.getOrder(id, guestOrderService.requireGuest(id, token)));
    }

    @GetMapping("/{id}/payment-status")
    public ResponseEntity<backend.dtos.responses.order.PaymentStatusResponse> getPaymentStatus(
            @PathVariable UUID id, @RequestHeader(name = TOKEN_HEADER, required = false) String token) {
        UUID guest = guestOrderService.requireGuest(id, token);
        rateLimitService.enforce("order:payment-status", guest.toString(), 60, 60);
        return ResponseEntity.ok(orderService.getPaymentStatus(id, guest));
    }

    @PostMapping("/{id}/cancel")
    public ResponseEntity<OrderResponse> cancel(
            @PathVariable UUID id, @RequestHeader(name = TOKEN_HEADER, required = false) String token) {
        return ResponseEntity.ok(orderService.cancelOrder(id, guestOrderService.requireGuest(id, token)));
    }

    @GetMapping("/{id}/returns")
    public ResponseEntity<List<ReturnResponse>> getReturns(
            @PathVariable UUID id, @RequestHeader(name = TOKEN_HEADER, required = false) String token) {
        return ResponseEntity.ok(returnService.getReturnsByOrder(id, guestOrderService.requireGuest(id, token)));
    }

    @PostMapping("/{id}/returns")
    public ResponseEntity<ReturnResponse> requestReturn(
            @PathVariable UUID id,
            @RequestHeader(name = TOKEN_HEADER, required = false) String token,
            @Valid @RequestBody BuyerInitiateReturnRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(returnService.requestReturn(id, guestOrderService.requireGuest(id, token), request));
    }

    private void limit(String scope, String email, HttpServletRequest http) {
        rateLimitService.enforce(scope + ":ip", ClientRequestContext.clientIp(http), PER_IP_LIMIT, WINDOW_SECONDS);
        rateLimitService.enforce(scope + ":email", TokenHashing.sha256(GuestUsers.normalizeEmail(email)),
                PER_EMAIL_LIMIT, WINDOW_SECONDS);
    }

    private void requireCaptcha(String token, HttpServletRequest http) {
        if (!captchaService.verify(token, ClientRequestContext.clientIp(http))) {
            throw new CaptchaRejectedException();
        }
    }
}
