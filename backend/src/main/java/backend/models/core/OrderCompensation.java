package backend.models.core;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import backend.models.enums.CompensationStatus;
import backend.models.enums.CompensationType;

import java.time.Instant;

@Entity
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Table(name = "order_compensations", indexes = {
        @Index(name = "idx_compensation_order", columnList = "order_id")
})
@EntityListeners(AuditingEntityListener.class)
public class OrderCompensation {

    @Id
    @org.hibernate.annotations.UuidGenerator(style = org.hibernate.annotations.UuidGenerator.Style.TIME)
    private java.util.UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false)
    private Order order;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private CompensationType type;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private CompensationStatus status = CompensationStatus.PENDING;

    @Column(nullable = true, length = 500)
    private String detail;

    @Column(nullable = true, length = 500)
    private String errorMessage;

    /** Stripe idempotency suffix of a refund; null for the first refund of a payment. */
    @Column(nullable = true, length = 64)
    private String refundKey;

    @Column(nullable = false)
    private int attempts = 0;

    @CreatedDate
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = true)
    private Instant completedAt;
}
