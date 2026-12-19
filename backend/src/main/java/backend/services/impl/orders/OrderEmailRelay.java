package backend.services.impl.orders;

import backend.dtos.responses.order.OrderResponse;
import backend.events.email.EmailEvent;
import backend.models.core.Order;
import backend.models.core.OrderEmail;
import backend.repositories.OrderEmailRepository;
import backend.repositories.OrderRepository;
import backend.services.intf.orders.GuestOrderService;
import backend.services.intf.orders.OrderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Hands queued order emails to the email worker. A row is marked sent only once Kafka has accepted
 * the message; otherwise it is tried again later, so an outage delays receipts but loses none.
 */
@Component
public class OrderEmailRelay {

    private static final Logger log = LoggerFactory.getLogger(OrderEmailRelay.class);

    static final Duration MAX_BACKOFF = Duration.ofHours(1);
    private static final int BATCH_SIZE = 50;
    private static final int WARN_AFTER_ATTEMPTS = 5;
    private static final long SEND_TIMEOUT_MS = 10_000;

    private final OrderEmailRepository emailRepository;
    private final OrderRepository orderRepository;
    private final OrderService orderService;
    private final GuestOrderService guestOrderService;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final TransactionTemplate transactionTemplate;
    private final String topic;
    private final boolean enabled;

    public OrderEmailRelay(
            OrderEmailRepository emailRepository,
            OrderRepository orderRepository,
            OrderService orderService,
            GuestOrderService guestOrderService,
            KafkaTemplate<String, Object> kafkaTemplate,
            TransactionTemplate transactionTemplate,
            @Value("${app.kafka.topics.email-events}") String topic,
            @Value("${app.order.email-relay.enabled:true}") boolean enabled) {
        this.emailRepository = emailRepository;
        this.orderRepository = orderRepository;
        this.orderService = orderService;
        this.guestOrderService = guestOrderService;
        this.kafkaTemplate = kafkaTemplate;
        this.transactionTemplate = transactionTemplate;
        this.topic = topic;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${app.order.email-relay.interval-ms:5000}")
    public void tick() {
        if (enabled) relay();
    }

    /** Sends one batch of due emails. Returns how many were sent. */
    public int relay() {
        Integer sent = transactionTemplate.execute(status -> {
            Instant now = Instant.now();
            List<OrderEmail> due = emailRepository.claimDue(now, BATCH_SIZE);
            int count = 0;
            for (OrderEmail email : due) {
                try {
                    kafkaTemplate.send(topic, email.getOrderId().toString(), build(email))
                            .get(SEND_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    email.setSentAt(now);
                    email.setLastError(null);
                    count++;
                } catch (Exception e) {
                    backOff(email, now, e);
                }
            }
            emailRepository.saveAll(due);
            return count;
        });
        return sent != null ? sent : 0;
    }

    private EmailEvent build(OrderEmail email) {
        Order order = orderRepository.findById(email.getOrderId()).orElseThrow();
        OrderResponse response = orderService.getOrder(order.getId(), order.getUser().getId());
        // A guest's link is created now, so the queue never holds a usable token.
        String guestToken = order.getContactEmail() != null ? guestOrderService.issueToken(order.getId()) : null;
        // Stable across republishing: if this batch rolls back after Kafka took the message, the
        // next attempt carries the same key and the email worker sends the receipt only once.
        return new EmailEvent.OrderReceiptEmail(order.notificationEmail(), order.getUser().getFirstName(),
                response, guestToken, "order-email:" + email.getOrderId() + ":" + email.getType());
    }

    private static void backOff(OrderEmail email, Instant now, Exception error) {
        int attempts = email.getAttempts() + 1;
        email.setAttempts(attempts);
        long seconds = Math.min(MAX_BACKOFF.toSeconds(), 5L << Math.min(attempts, 20));
        email.setNextAttemptAt(now.plusSeconds(seconds));
        String message = error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName();
        email.setLastError(message.length() > 500 ? message.substring(0, 500) : message);
        if (attempts == 1 || attempts >= WARN_AFTER_ATTEMPTS) {
            log.warn("[ORDER EMAIL] {} for order {} not sent ({} attempts), will retry",
                    email.getType(), email.getOrderId(), attempts, error);
        }
    }
}
