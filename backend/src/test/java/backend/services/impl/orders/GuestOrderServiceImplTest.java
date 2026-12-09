package backend.services.impl.orders;

import backend.dtos.requests.order.CreateOrderRequest;
import backend.dtos.responses.order.GuestOrderResponse;
import backend.dtos.responses.order.OrderResponse;
import backend.exceptions.http.ResourceNotFoundException;
import backend.models.core.GuestOrderToken;
import backend.repositories.GuestOrderTokenRepository;
import backend.repositories.OrderRepository;
import backend.services.intf.orders.OrderService;
import backend.services.intf.support.EmailService;
import backend.testutil.TestIds;
import backend.utilities.TokenHashing;
import backend.utils.GuestUsers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GuestOrderServiceImplTest {

    private static final UUID ORDER_ID = TestIds.uuid(1);
    private static final UUID GUEST_ID = TestIds.uuid(2);
    private static final String EMAIL = "grace@example.com";

    private final OrderService orderService = mock(OrderService.class);
    private final OrderRepository orders = mock(OrderRepository.class);
    private final GuestOrderTokenRepository tokens = mock(GuestOrderTokenRepository.class);
    private final EmailService emails = mock(EmailService.class);
    private final GuestOrderServiceImpl service = new GuestOrderServiceImpl(orderService, orders, tokens, emails, 90);
    private final CreateOrderRequest request = new CreateOrderRequest();
    private final OrderResponse order = mock(OrderResponse.class);

    @BeforeEach
    void setUp() {
        when(order.getId()).thenReturn(ORDER_ID);
    }

    @Test
    void create_storesOnlyTheHashAndEmailsTheLink() {
        when(orderService.createGuestOrder(EMAIL, request, "key")).thenReturn(order);

        GuestOrderResponse response = service.create(" Grace@Example.com ", request, "key");

        ArgumentCaptor<GuestOrderToken> stored = ArgumentCaptor.forClass(GuestOrderToken.class);
        verify(tokens).save(stored.capture());
        assertEquals(43, response.accessToken().length(), "256 bits, base64url");
        assertEquals(TokenHashing.sha256(response.accessToken()), stored.getValue().getTokenHash());
        assertEquals(ORDER_ID, stored.getValue().getOrderId());
        assertTrue(stored.getValue().getExpiresAt().isAfter(Instant.now().plus(Duration.ofDays(89))));
        verify(emails).sendGuestOrderLinkEmail(EMAIL, ORDER_ID, response.accessToken());
    }

    @Test
    void findForKey_issuesANewTokenWithoutAnotherEmail() {
        when(orderService.findGuestOrderForKey(EMAIL, request, "key")).thenReturn(Optional.of(order));

        assertTrue(service.findForKey(EMAIL, request, "key").isPresent());

        verify(tokens).save(any());
        verify(emails, never()).sendGuestOrderLinkEmail(any(), any(), any());
    }

    @Test
    void requireGuest_needsAMatchingToken() {
        when(tokens.findGuestUserId(eq(ORDER_ID), eq(TokenHashing.sha256("good")), any()))
                .thenReturn(Optional.of(GUEST_ID));

        assertEquals(GUEST_ID, service.requireGuest(ORDER_ID, "good"));
        assertThrows(ResourceNotFoundException.class, () -> service.requireGuest(ORDER_ID, "bad"));
        assertThrows(ResourceNotFoundException.class, () -> service.requireGuest(ORDER_ID, null));
    }

    @Test
    void resendLink_writesOnlyToTheOrdersOwnAddress() {
        service.resendLink(ORDER_ID, "someone@example.com");
        verify(emails, never()).sendGuestOrderLinkEmail(any(), any(), any());

        when(orders.existsByIdAndContactEmail(ORDER_ID, EMAIL)).thenReturn(true);
        service.resendLink(ORDER_ID, "GRACE@example.com");
        verify(emails).sendGuestOrderLinkEmail(eq(EMAIL), eq(ORDER_ID), any());
    }

    @Test
    void guestUsers_conventions() {
        assertTrue(GuestUsers.isPlaceholder(GuestUsers.newPlaceholderEmail()));
        assertFalse(GuestUsers.isPlaceholder(EMAIL));
        assertFalse(GuestUsers.isPlaceholder(null));
        assertEquals(GuestUsers.riskSubject(EMAIL), GuestUsers.riskSubject(" Grace@Example.com"));
        assertNotEquals(GuestUsers.riskSubject(EMAIL), GuestUsers.riskSubject("ada@example.com"));
    }
}
