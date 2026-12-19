package backend.services.impl.orders;

import backend.models.core.OrderCompensation;
import backend.models.enums.CompensationStatus;
import backend.repositories.OrderCompensationRepository;
import backend.models.enums.OrderStatus;
import backend.repositories.OrderPaymentView;
import backend.repositories.OrderRepository;
import backend.testutil.TestIds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderCompensationSchedulerTest {

    private OrderRepository orderRepository;
    private OrderCompensationRepository compensationRepository;
    private OrderServiceImpl orderService;
    private OrderCompensationScheduler scheduler;

    @BeforeEach
    void setUp() {
        orderRepository = mock(OrderRepository.class);
        compensationRepository = mock(OrderCompensationRepository.class);
        orderService = mock(OrderServiceImpl.class);
        scheduler = new OrderCompensationScheduler(
                orderRepository,
                compensationRepository,
                orderService);
    }

    @Test
    void compensateStaleOrders_continuesWhenAnOrderCannotBeClosed() {
        UUID first = TestIds.uuid(3);
        UUID second = TestIds.uuid(4);
        when(orderRepository.findExpiredHoldIds(any(), any(), any())).thenReturn(List.of(first, second));
        doThrow(new RuntimeException("boom")).when(orderService).expireUnpaidOrder(first);

        scheduler.compensateStaleOrders();

        verify(orderService).expireUnpaidOrder(first);
        verify(orderService).expireUnpaidOrder(second);
    }

    @Test
    void compensateStaleOrders_continuesAfterTheLastIdOfAFullPage() {
        List<UUID> fullPage = IntStream.range(0, OrderCompensationScheduler.PAGE_SIZE)
                .mapToObj(i -> new UUID(1L, i)).toList();
        UUID last = fullPage.get(fullPage.size() - 1);
        UUID next = new UUID(2L, 0L);
        when(orderRepository.findExpiredHoldIds(any(), any(), any())).thenReturn(fullPage);
        when(orderRepository.findExpiredHoldIds(any(), eq(last), any())).thenReturn(List.of(next));

        scheduler.compensateStaleOrders();

        verify(orderService).expireUnpaidOrder(next);
    }

    @Test
    void reconcilePayments_continuesWhenStripeFailsForOneOrder() {
        OrderPaymentView first = new OrderPaymentView(TestIds.uuid(3), OrderStatus.RESERVED, "pi_1");
        OrderPaymentView second = new OrderPaymentView(TestIds.uuid(4), OrderStatus.RESERVED, "pi_2");
        when(orderRepository.findAwaitingPayment(any(), any(), any(), any())).thenReturn(List.of(first, second));
        doThrow(new RuntimeException("boom")).when(orderService).reconcilePayment(first);

        scheduler.reconcilePayments();

        verify(orderService).reconcilePayment(second);
    }

    @Test
    void retryFailedCompensations_retriesEachClaimableRecord() {
        OrderCompensation first = compensation(TestIds.uuid(5));
        OrderCompensation second = compensation(TestIds.uuid(6));
        when(compensationRepository.findAllByStatusInAndAttemptsLessThan(any(), eq(5)))
                .thenReturn(List.of(first, second));

        scheduler.retryFailedCompensations();

        verify(orderService).retryCompensation(first);
        verify(orderService).retryCompensation(second);
    }

    @Test
    void retryFailedCompensations_continuesAfterException() {
        OrderCompensation first = compensation(TestIds.uuid(7));
        OrderCompensation second = compensation(TestIds.uuid(8));
        when(compensationRepository.findAllByStatusInAndAttemptsLessThan(any(), eq(5)))
                .thenReturn(List.of(first, second));
        doThrow(new RuntimeException("boom")).when(orderService).retryCompensation(first);

        scheduler.retryFailedCompensations();

        verify(orderService).retryCompensation(first);
        verify(orderService).retryCompensation(second);
    }

    private OrderCompensation compensation(java.util.UUID id) {
        OrderCompensation compensation = new OrderCompensation();
        compensation.setId(id);
        compensation.setStatus(CompensationStatus.FAILED);
        compensation.setAttempts(1);
        return compensation;
    }
}
