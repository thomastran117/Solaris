package backend.services.impl.orders;

import backend.models.core.OrderCompensation;
import backend.models.enums.CompensationStatus;
import backend.repositories.OrderCompensationRepository;
import backend.repositories.OrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Closes orders whose stock hold has run out and works off queued or failed compensation rows.
 *
 * <ul>
 *   <li><b>Expired holds</b>: each order is settled with Stripe first and handled in its own
 *       transaction, so one that cannot be closed yet does not hold up the others.</li>
 *   <li><b>Compensation rows</b>: refunds that did not complete right after their order was closed,
 *       and older failed rows, tried up to five times.</li>
 * </ul>
 */
@Component
public class OrderCompensationScheduler {

    private static final Logger log = LoggerFactory.getLogger(OrderCompensationScheduler.class);

    static final int PAGE_SIZE = 200;
    private static final UUID FIRST_ID = new UUID(0L, 0L);

    private final OrderRepository orderRepository;
    private final OrderCompensationRepository compensationRepository;
    private final OrderServiceImpl orderService;

    public OrderCompensationScheduler(
            OrderRepository orderRepository,
            OrderCompensationRepository compensationRepository,
            OrderServiceImpl orderService) {
        this.orderRepository = orderRepository;
        this.compensationRepository = compensationRepository;
        this.orderService = orderService;
    }

    @Scheduled(fixedDelayString = "${app.order.compensation.interval-ms:300000}")
    public void compensateStaleOrders() {
        Instant now = Instant.now();
        UUID after = FIRST_ID;
        List<UUID> page;
        do {
            page = orderRepository.findExpiredHoldIds(now, after, PageRequest.of(0, PAGE_SIZE));
            for (UUID orderId : page) {
                try {
                    orderService.expireUnpaidOrder(orderId);
                } catch (Exception e) {
                    log.error("Could not close expired order {}; will retry: {}", orderId, e.getMessage());
                }
                after = orderId;
            }
        } while (page.size() == PAGE_SIZE);
    }

    @Scheduled(fixedDelayString = "${app.order.compensation.retry-interval-ms:600000}")
    public void retryFailedCompensations() {
        List<OrderCompensation> open = compensationRepository.findAllByStatusInAndAttemptsLessThan(
                List.of(CompensationStatus.PENDING, CompensationStatus.FAILED),
                OrderServiceImpl.MAX_COMPENSATION_ATTEMPTS);

        if (!open.isEmpty()) {
            log.info("Retrying {} open compensation records", open.size());
        }

        for (OrderCompensation compensation : open) {
            try {
                orderService.retryCompensation(compensation);
            } catch (Exception e) {
                log.error("Compensation retry failed for record {}: {}", compensation.getId(), e.getMessage());
            }
        }
    }
}
