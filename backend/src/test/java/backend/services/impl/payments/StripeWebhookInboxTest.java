package backend.services.impl.payments;

import backend.exceptions.http.ConflictException;
import backend.repositories.StripeWebhookEventRepository;
import backend.services.intf.payments.PaymentService.WebhookEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class StripeWebhookInboxTest {

    private static final WebhookEvent EVENT =
            new WebhookEvent("evt_1", "charge.dispute.created", "dp_1", "charge", Map.of("paymentIntentId", "pi_1"));

    private final StripeWebhookEventRepository repository = mock(StripeWebhookEventRepository.class);
    private final StripeWebhookInbox inbox = new StripeWebhookInbox(repository);
    private final Runnable handler = mock(Runnable.class);

    @BeforeEach
    void setUp() {
        claimReturns(1);
    }

    @Test
    void marksTheEventDoneAfterTheHandler() {
        inbox.process(StripeWebhookInbox.ORDERS, EVENT, handler);

        verify(repository).claim(any(), eq("ORDERS"), eq("evt_1"), eq("charge.dispute.created"),
                eq("dp_1"), eq("pi_1"), any(), any());
        verify(handler).run();
        verify(repository).markDone(eq("ORDERS"), eq("evt_1"), any());
    }

    @Test
    void acknowledgesAFinishedEventWithoutRunningIt() {
        claimReturns(0);
        when(repository.findStatus("ORDERS", "evt_1")).thenReturn(Optional.of("DONE"));

        inbox.process(StripeWebhookInbox.ORDERS, EVENT, handler);

        verifyNoInteractions(handler);
    }

    @Test
    void refusesAnEventThatIsStillBeingProcessed() {
        claimReturns(0);
        when(repository.findStatus("ORDERS", "evt_1")).thenReturn(Optional.of("PROCESSING"));

        assertThrows(ConflictException.class, () -> inbox.process(StripeWebhookInbox.ORDERS, EVENT, handler));
        verifyNoInteractions(handler);
    }

    @Test
    void surfacesTheHandlerErrorEvenWhenTheReleaseFails() {
        IllegalStateException failure = new IllegalStateException("transient");
        org.mockito.Mockito.doThrow(failure).when(handler).run();
        when(repository.markFailed(any())).thenThrow(new IllegalStateException("database down"));

        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> inbox.process(StripeWebhookInbox.ORDERS, EVENT, handler)));
        verify(repository).markFailed(any());
        verify(repository, never()).markDone(any(), any(), any());
    }

    private void claimReturns(int rows) {
        when(repository.claim(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(rows);
    }
}
