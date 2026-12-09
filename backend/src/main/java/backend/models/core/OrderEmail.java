package backend.models.core;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/** An email about an order, waiting to be handed to the email worker or already handed over. */
@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "order_email_outbox",
        uniqueConstraints = @UniqueConstraint(name = "uk_order_email", columnNames = {"order_id", "type"}))
public class OrderEmail {

    public static final String RECEIPT = "RECEIPT";

    @Id
    private UUID id;

    @Column(nullable = false)
    private UUID orderId;

    @Column(nullable = false, length = 20)
    private String type;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant nextAttemptAt;

    /** When Kafka accepted it. Delivery itself is the email worker's job. */
    @Column
    private Instant sentAt;

    @Column(nullable = false)
    private int attempts;

    @Column(length = 500)
    private String lastError;
}
