package backend.services.impl.orders;

import backend.dtos.requests.order.CreateOrderRequest;
import backend.dtos.responses.order.GuestOrderResponse;
import backend.dtos.responses.order.OrderResponse;
import backend.exceptions.http.ResourceNotFoundException;
import backend.models.core.GuestOrderToken;
import backend.repositories.GuestOrderTokenRepository;
import backend.repositories.OrderRepository;
import backend.services.intf.orders.GuestOrderService;
import backend.services.intf.orders.OrderService;
import backend.services.intf.support.EmailService;
import backend.utilities.TokenHashing;
import backend.utils.GuestUsers;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

@Service
public class GuestOrderServiceImpl implements GuestOrderService {

    private static final int TOKEN_BYTES = 32;

    private final OrderService orderService;
    private final OrderRepository orderRepository;
    private final GuestOrderTokenRepository tokenRepository;
    private final EmailService emailService;
    private final Duration tokenValidity;
    private final SecureRandom random = new SecureRandom();

    public GuestOrderServiceImpl(
            OrderService orderService,
            OrderRepository orderRepository,
            GuestOrderTokenRepository tokenRepository,
            EmailService emailService,
            @Value("${app.checkout.guest-token-days:90}") int tokenDays) {
        this.orderService = orderService;
        this.orderRepository = orderRepository;
        this.tokenRepository = tokenRepository;
        this.emailService = emailService;
        this.tokenValidity = Duration.ofDays(tokenDays);
    }

    @Override
    public Optional<GuestOrderResponse> findForKey(String contactEmail, CreateOrderRequest request, String idempotencyKey) {
        return orderService.findGuestOrderForKey(GuestUsers.normalizeEmail(contactEmail), request, idempotencyKey)
                .map(order -> new GuestOrderResponse(order, issueToken(order.getId())));
    }

    @Override
    public GuestOrderResponse create(String contactEmail, CreateOrderRequest request, String idempotencyKey) {
        String email = GuestUsers.normalizeEmail(contactEmail);
        OrderResponse order = orderService.createGuestOrder(email, request, idempotencyKey);
        String token = issueToken(order.getId());
        emailService.sendGuestOrderLinkEmail(email, order.getId(), token);
        return new GuestOrderResponse(order, token);
    }

    @Override
    public UUID requireGuest(UUID orderId, String token) {
        return Optional.ofNullable(token)
                .flatMap(t -> tokenRepository.findGuestUserId(orderId, TokenHashing.sha256(t), Instant.now()))
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + orderId));
    }

    @Override
    public void resendLink(UUID orderId, String contactEmail) {
        String email = GuestUsers.normalizeEmail(contactEmail);
        if (orderRepository.existsByIdAndContactEmail(orderId, email)) {
            emailService.sendGuestOrderLinkEmail(email, orderId, issueToken(orderId));
        }
    }

    @Override
    public String issueToken(UUID orderId) {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        GuestOrderToken stored = new GuestOrderToken();
        stored.setOrderId(orderId);
        stored.setTokenHash(TokenHashing.sha256(token));
        stored.setCreatedAt(Instant.now());
        stored.setExpiresAt(Instant.now().plus(tokenValidity));
        tokenRepository.save(stored);
        return token;
    }
}
