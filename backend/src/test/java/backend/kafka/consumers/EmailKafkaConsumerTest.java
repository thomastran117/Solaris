package backend.kafka.consumers;

import backend.events.email.EmailEvent;
import backend.kafka.workers.EmailSender;
import backend.services.intf.CacheService;
import backend.testutil.TestIds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EmailKafkaConsumerTest {

    private static final String TOPIC = "email-events";

    private EmailSender  sender;
    private CacheService cacheService;
    private EmailKafkaConsumer consumer;

    @BeforeEach
    void setUp() {
        sender      = mock(EmailSender.class);
        cacheService = mock(CacheService.class);
        consumer    = new EmailKafkaConsumer(sender, cacheService);
    }

    @Test
    void onEmailEvent_lockAcquired_callsSender() {
        when(cacheService.tryLock(anyString(), anyString(), anyLong())).thenReturn(true);
        EmailEvent event = emailEvent();

        consumer.onEmailEvent(event, TOPIC, 0, 1L);

        verify(sender).send(event);
    }

    @Test
    void onEmailEvent_duplicateOffset_skipsSender() {
        when(cacheService.tryLock(anyString(), anyString(), anyLong())).thenReturn(false);

        consumer.onEmailEvent(emailEvent(), TOPIC, 0, 2L);

        verify(sender, never()).send(any(EmailEvent.class));
    }

    @Test
    void onEmailEvent_redisThrows_proceedsWithoutDedupAndCallsSender() {
        when(cacheService.tryLock(anyString(), anyString(), anyLong()))
                .thenThrow(new RuntimeException("Redis down"));
        EmailEvent event = emailEvent();

        assertDoesNotThrow(() -> consumer.onEmailEvent(event, TOPIC, 0, 3L));

        verify(sender).send(event);
    }

    @Test
    void onEmailEvent_dedupKeyUsesTopicPartitionOffset() {
        when(cacheService.tryLock(anyString(), anyString(), anyLong())).thenReturn(true);

        consumer.onEmailEvent(emailEvent(), TOPIC, 2, 42L);

        verify(cacheService).tryLock(
                eq("email:dedup:" + TOPIC + ":2:42"),
                anyString(),
                anyLong());
    }

    @Test
    void onEmailEvent_withDeliveryKey_dedupsOnTheKeyNotTheOffset() {
        when(cacheService.tryLock(eq("email:dedup:order-email:o1:RECEIPT"), anyString(), anyLong()))
                .thenReturn(true, false);
        EmailEvent receipt = receipt();

        consumer.onEmailEvent(receipt, TOPIC, 0, 5L);
        // The same receipt published again after a relay rollback: a new offset, the same key.
        consumer.onEmailEvent(receipt, TOPIC, 1, 9L);

        verify(sender).send(receipt);
        verify(cacheService, never()).tryLock(eq("email:dedup:" + TOPIC + ":0:5"), anyString(), anyLong());
    }

    @Test
    void onEmailEvent_sendFails_releasesTheClaimSoTheRetrySends() {
        when(cacheService.tryLock(anyString(), anyString(), anyLong())).thenReturn(true);
        EmailEvent event = emailEvent();
        doThrow(new IllegalStateException("smtp down")).when(sender).send(event);

        assertThrows(IllegalStateException.class, () -> consumer.onEmailEvent(event, TOPIC, 0, 7L));

        verify(cacheService).unlock("email:dedup:" + TOPIC + ":0:7", "1");
    }

    @Test
    void onEmailEvent_sendFailsWithoutRedis_rethrowsWithoutReleasing() {
        when(cacheService.tryLock(anyString(), anyString(), anyLong())).thenThrow(new RuntimeException("down"));
        EmailEvent event = emailEvent();
        doThrow(new IllegalStateException("smtp down")).when(sender).send(event);

        assertThrows(IllegalStateException.class, () -> consumer.onEmailEvent(event, TOPIC, 0, 8L));

        verify(cacheService, never()).unlock(anyString(), anyString());
    }

    private static EmailEvent receipt() {
        return new EmailEvent.OrderReceiptEmail("buyer@example.com", "Sam", null, null, "order-email:o1:RECEIPT");
    }

    private static EmailEvent emailEvent() {
        // EmailEvent is a sealed interface — use a concrete permitted type instead of mocking.
        return new EmailEvent.VerificationEmail("test@example.com", "tok123");
    }
}
